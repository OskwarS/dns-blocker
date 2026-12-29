package dnsblocker.server;

import static dnsblocker.testing.Packets.A_IN;
import static dnsblocker.testing.Packets.EXAMPLE_COM;
import static dnsblocker.testing.Packets.bytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.blocklist.HashDomainSet;
import dnsblocker.cache.DnsCache;
import dnsblocker.panel.BypassCheck;
import dnsblocker.stats.Outcome;
import dnsblocker.stats.QueryEntry;
import dnsblocker.stats.Stats;
import dnsblocker.testing.FakeUpstream;
import dnsblocker.testing.FakeUpstream.Behavior;
import dnsblocker.upstream.NetworkUpstream;
import java.io.IOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DnsServerTest {
    private static final byte[] QUERY = bytes("1234 0100 0001 0000 0000 0000", EXAMPLE_COM, A_IN);
    private static final byte[] SERVFAIL = bytes("1234 8182 0001 0000 0000 0000", EXAMPLE_COM, A_IN);

    private final BypassCheck bypassCheck = new BypassCheck();
    private final Stats stats = new Stats(InstantSource.system());

    private static final Blocklist BLOCKLIST = new Blocklist(
            new HashDomainSet(Set.of("ads.example.com")), new HashDomainSet(Set.of()));

    @Test
    void answersBlockedDomainWithoutAskingUpstream() throws Exception {
        String adsExampleCom = "03 616473 " + EXAMPLE_COM;
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            assertArrayEquals(
                    bytes("1234 8180 0001 0001 0000 0000", adsExampleCom, A_IN,
                            "c00c 0001 0001 0000003c 0004 00000000"),
                    ask(server, bytes("1234 0100 0001 0000 0000 0000", adsExampleCom, A_IN)));
            assertTrue(upstream.receivedIds().isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void forwardsQueryOverLoopback(String address) throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, address)) {
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(server, QUERY));
        }
    }

    @Test
    void answersServfailWhenUpstreamIsSilentAndRecoversLater() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(Behavior.SILENT, Behavior.SILENT);
                DnsServer server = start(upstream, 100, "127.0.0.1")) {
            assertArrayEquals(SERVFAIL, ask(server, QUERY));
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(server, QUERY));
        }
    }

    @Test
    void ignoresPacketsThatMustNotBeAnswered() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            byte[] response = FakeUpstream.answer(QUERY);
            assertThrows(SocketTimeoutException.class, () -> ask(server, response, 200));
            assertThrows(SocketTimeoutException.class, () -> ask(server, bytes("1234 01"), 200));
            assertTrue(upstream.receivedIds().isEmpty());
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(server, QUERY));
        }
    }

    @Test
    void reportsMalformedAndUnsupportedQueries() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            assertArrayEquals(bytes("1234 8181 0000 0000 0000 0000"),
                    ask(server, bytes("1234 0100 0002 0000 0000 0000")));
            // Kod operacji 5 (UPDATE) to nie jest zwykłe pytanie: NOTIMP.
            assertArrayEquals(bytes("1234 a884 0001 0000 0000 0000", EXAMPLE_COM, "0006 0001"),
                    ask(server, bytes("1234 2800 0001 0000 0000 0000", EXAMPLE_COM, "0006 0001")));
            assertTrue(upstream.receivedIds().isEmpty());
        }
    }

    @Test
    void survivesClientThatDisappearsBeforeAnswer() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(Duration.ofMillis(50));
                DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            for (int i = 0; i < 5; i++) {
                try (DatagramSocket client = new DatagramSocket()) {
                    client.send(new DatagramPacket(QUERY, QUERY.length, server.boundAddresses().getFirst()));
                }
            }
            Thread.sleep(150);
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(server, QUERY));
        }
    }

    @Test
    void handlesManySlowQueriesAtOnce() throws Exception {
        int queries = 200; // po kolei zajęłoby to 40 s
        try (FakeUpstream upstream = new FakeUpstream(Duration.ofMillis(200));
                DnsServer server = start(upstream, 2000, "127.0.0.1");
                var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            long start = System.nanoTime();
            List<Future<byte[]>> answers = new ArrayList<>();
            for (int i = 0; i < queries; i++) {
                byte[] query = queryForSubdomain(i); // różne nazwy, żeby nie pomógł cache
                answers.add(clients.submit(() -> ask(server, query)));
            }
            for (int i = 0; i < queries; i++) {
                assertArrayEquals(FakeUpstream.answer(queryForSubdomain(i)), answers.get(i).get());
            }
            assertEquals(queries, upstream.receivedIds().size());
            long millis = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertTrue(millis < 2000, "trwało " + millis + " ms");
        }
    }

    @Test
    void releasesFirstPortWhenSecondIsTaken() throws Exception {
        try (DatagramSocket taken = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            int freePort;
            try (DatagramSocket probe = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
                freePort = probe.getLocalPort();
            }
            InetSocketAddress free = new InetSocketAddress("127.0.0.1", freePort);
            try (DnsServer server = new DnsServer(new QueryHandler(BLOCKLIST, newCache(), (query, parsed, tcp) -> query, stats, bypassCheck),
                    List.of(free, (InetSocketAddress) taken.getLocalSocketAddress()), 1000)) {
                assertThrows(BindException.class, server::start);
                new DatagramSocket(free).close();
            }
        }
    }

    @Test
    void answersRepeatedQuestionFromCache() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            ask(server, QUERY);
            byte[] again = bytes("beef 0100 0001 0000 0000 0000", EXAMPLE_COM, A_IN);

            assertArrayEquals(Arrays.copyOf(again, 2), Arrays.copyOf(ask(server, again), 2));
            assertEquals(1, upstream.receivedIds().size());
        }
    }

    @Test
    void recordsHowEachQueryWasAnswered() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(Duration.ofMillis(20), Behavior.ANSWER,
                Behavior.SILENT, Behavior.SILENT);
                DnsServer server = start(upstream, 100, "127.0.0.1")) {
            ask(server, QUERY);
            ask(server, QUERY);
            ask(server, queryForSubdomain(0));
            ask(server, bytes("1234 0100 0001 0000 0000 0000", "03 616473", EXAMPLE_COM, A_IN));
            ask(server, bytes("1234 0100 0002 0000 0000 0000")); // bez nazwy nie ma czego zapisać
        }
        List<QueryEntry> entries = stats.snapshot().recent().reversed();

        assertEquals(List.of(Outcome.FORWARDED, Outcome.CACHE, Outcome.ERROR, Outcome.BLOCKED),
                entries.stream().map(QueryEntry::outcome).toList());
        assertEquals(List.of("example.com", "example.com", "aaaa.example.com", "ads.example.com"),
                entries.stream().map(QueryEntry::domain).toList());
        assertTrue(entries.getFirst().nanos() >= Duration.ofMillis(20).toNanos(), entries.toString());
    }

    @Test
    void answersSpecialNamesItselfAndKeepsThemOutOfStats() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000, "127.0.0.1")) {
            String token = bypassCheck.newToken();
            String checkName = "10" + HexFormat.of().formatHex(token.getBytes(StandardCharsets.US_ASCII))
                    + "05 636865636b 0a 646e73626c6f636b6572 04 74657374 00";
            // use-application-dns.net: Firefox pyta o tę nazwę, zanim sam włączy szyfrowany DNS.
            String firefoxName = "13 7573652d6170706c69636174696f6e2d646e73 03 6e6574 00";

            for (String name : List.of(checkName, firefoxName)) {
                assertArrayEquals(bytes("1234 8183 0001 0000 0000 0000", name, A_IN),
                        ask(server, bytes("1234 0100 0001 0000 0000 0000", name, A_IN)));
            }
            assertTrue(bypassCheck.wasSeen(token));
            assertTrue(upstream.receivedIds().isEmpty());
            assertEquals(0, stats.snapshot().total());
        }
    }

    private static DnsCache newCache() {
        return new DnsCache(1000, InstantSource.system());
    }

    private static byte[] queryForSubdomain(int number) {
        return bytes("1234 0100 0001 0000 0000 0000", "04", "%08x".formatted(0x61616161 + number),
                EXAMPLE_COM, A_IN);
    }

    private DnsServer start(FakeUpstream upstream, int timeoutMillis, String address) throws IOException {
        DnsServer server = TestServers.start(new QueryHandler(BLOCKLIST, newCache(),
                new NetworkUpstream(List.of(upstream.address()), Duration.ofMillis(timeoutMillis)), stats, bypassCheck),
                address, 1000, Duration.ofSeconds(10));
        assertEquals(1, server.boundAddresses().size());
        return server;
    }

    private static byte[] ask(DnsServer server, byte[] query) throws IOException {
        return TestServers.askUdp(server, query, 5000);
    }

    private static byte[] ask(DnsServer server, byte[] query, int timeoutMillis) throws IOException {
        return TestServers.askUdp(server, query, timeoutMillis);
    }
}
