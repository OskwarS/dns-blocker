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
import dnsblocker.testing.FakeUpstream;
import dnsblocker.testing.FakeUpstream.Behavior;
import dnsblocker.upstream.NetworkUpstream;
import java.io.IOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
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
            try (DnsServer server = new DnsServer(new QueryHandler(BLOCKLIST, newCache(), (query, parsed) -> query),
                    List.of(free, (InetSocketAddress) taken.getLocalSocketAddress()))) {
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

    private static DnsCache newCache() {
        return new DnsCache(1000, InstantSource.system());
    }

    private static byte[] queryForSubdomain(int number) {
        return bytes("1234 0100 0001 0000 0000 0000", "04", "%08x".formatted(0x61616161 + number),
                EXAMPLE_COM, A_IN);
    }

    private static DnsServer start(FakeUpstream upstream, int timeoutMillis, String address) throws IOException {
        QueryHandler handler = new QueryHandler(BLOCKLIST, newCache(),
                new NetworkUpstream(List.of(upstream.address()), Duration.ofMillis(timeoutMillis)));
        DnsServer server = new DnsServer(handler, List.of(new InetSocketAddress(address, 0)));
        server.start();
        assertEquals(1, server.boundAddresses().size());
        return server;
    }

    private static byte[] ask(DnsServer server, byte[] query) throws IOException {
        return ask(server, query, 5000);
    }

    private static byte[] ask(DnsServer server, byte[] query, int timeoutMillis) throws IOException {
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(timeoutMillis);
            client.send(new DatagramPacket(query, query.length, server.boundAddresses().getFirst()));
            DatagramPacket answer = new DatagramPacket(new byte[4096], 4096);
            client.receive(answer);
            return Arrays.copyOf(answer.getData(), answer.getLength());
        }
    }
}
