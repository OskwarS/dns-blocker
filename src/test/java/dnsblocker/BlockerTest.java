package dnsblocker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.blocklist.HashDomainSet;
import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.ResponseBuilder;
import dnsblocker.upstream.NetworkUpstream;
import dnsblocker.upstream.Upstream;
import dnsblocker.windows.AdapterDns;
import dnsblocker.windows.FakeSystemDns;
import dnsblocker.windows.PortOwner;
import dnsblocker.windows.ProcessRunner;
import dnsblocker.windows.StateFile;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Kolejność startu i zamykania. Serwer jest prawdziwy, a Windows i internet udawane. */
class BlockerTest {
    private static final AdapterDns WIFI = new AdapterDns("wifi", "Wi-Fi", List.of(), List.of(),
            List.of("172.20.10.1"), List.of("fe80::1%12"));
    private static final AdapterDns ETHERNET = new AdapterDns("eth", "Ethernet", List.of("192.0.2.1"), List.of(),
            List.of("192.0.2.1"), List.of("fec0:0:0:ffff::1"));

    @TempDir
    Path dir;
    private final FakeSystemDns dns = new FakeSystemDns(WIFI, ETHERNET);
    private final Map<String, AdapterDns> before = Map.copyOf(dns.adapters);
    /** Wspólny dziennik zdarzeń całego startu. */
    private final List<String> events = dns.operations;
    private final List<InetAddress> usedUpstreams = new ArrayList<>();
    private Upstream upstream = (packet, query, tcp) -> {
        events.add("zapytanie");
        return ResponseBuilder.blocked(packet, query); // poprawna odpowiedź z jakimś adresem
    };
    private Blocker.BlocklistSource list = () -> {
        events.add("lista");
        return new Blocklist(new HashDomainSet(Set.of("ads.example")), new HashDomainSet(Set.of()));
    };
    private Blocker blocker;

    private Blocker create(boolean systemDns, int port, int panelPort, List<InetAddress> upstreams) {
        Options options = new Options(
                Options.Command.START, systemDns, port, upstreams, Options.DEFAULT_LIST, panelPort);
        blocker = new Blocker(options, dns, new StateFile(dir.resolve("state")), dir.resolve("lock"),
                new PortOwner(new ProcessRunner(Duration.ofSeconds(10))), () -> list.load(),
                servers -> {
                    usedUpstreams.addAll(servers);
                    return upstream;
                }, new PrintStream(OutputStream.nullOutputStream()));
        return blocker;
    }

    private Blocker create() {
        return create(true, 0, 0, List.of());
    }

    @AfterEach
    void close() throws IOException {
        if (blocker != null) {
            blocker.close();
        }
    }

    private void assertNothingChanged() {
        assertEquals(before, dns.adapters);
        assertFalse(events.stream().anyMatch(event -> event.startsWith("zmiana")), events.toString());
    }

    @Test
    void changesSystemDnsOnlyAfterEverythingWorks() throws Exception {
        create().start();

        assertEquals(List.of("lista", "zapytanie", "zmiana wifi", "zmiana eth", "czyszczenie"), events);
    }

    @Test
    void recoversAfterCrashBeforeReadingServers() throws Exception {
        new StateFile(dir.resolve("state")).save(List.of(WIFI));
        dns.setManual("wifi", List.of("127.0.0.1"), List.of("::1"));

        create().start();
        assertEquals(List.of("przywrócenie wifi", "czyszczenie", "lista"), events.subList(0, 3));

        blocker.close();
        assertEquals(before, dns.adapters);
    }

    @Test
    void usesSystemServersIpv4FirstWithoutPlaceholders() throws Exception {
        create().start();

        assertEquals(List.of(InetAddress.ofLiteral("172.20.10.1"), InetAddress.ofLiteral("192.0.2.1"),
                InetAddress.ofLiteral("fe80::1%12")), usedUpstreams);
    }

    @Test
    void prefersServersGivenByUser() throws Exception {
        create(true, 0, 0, List.of(InetAddress.ofLiteral("9.9.9.9"))).start();

        assertEquals(List.of(InetAddress.ofLiteral("9.9.9.9")), usedUpstreams);
    }

    @Test
    void testModeNeverTouchesSystem() throws Exception {
        create(false, 0, 0, List.of(InetAddress.ofLiteral("9.9.9.9"))).start();
        blocker.close();

        assertEquals(List.of("lista"), events);
        assertEquals(before, dns.adapters);
    }

    @Test
    void changesNothingWhenListFails() {
        list = () -> {
            throw new IOException("brak listy");
        };
        assertThrows(IOException.class, create()::start);
        assertNothingChanged();
    }

    @Test
    void changesNothingWhenUpstreamDoesNotAnswer() {
        upstream = (packet, query, tcp) -> {
            throw new IOException("brak internetu");
        };
        IOException e = assertThrows(IOException.class, create()::start);
        assertTrue(e.getMessage().contains("172.20.10.1"), e.getMessage());
        assertNothingChanged();
    }

    @Test
    void namesProgramUsingDnsPort() throws Exception {
        try (DatagramSocket other = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            IOException e = assertThrows(IOException.class,
                    create(true, other.getLocalPort(), 0, List.of())::start);
            assertTrue(e.getMessage().contains("java.exe (PID " + ProcessHandle.current().pid()), e.getMessage());
        }
        assertNothingChanged();
    }

    @Test
    void changesNothingWhenPanelPortIsTaken() throws Exception {
        try (ServerSocket other = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"))) {
            IOException e = assertThrows(IOException.class,
                    create(true, 0, other.getLocalPort(), List.of())::start);
            assertTrue(e.getMessage().contains("java.exe"), e.getMessage());
        }
        assertNothingChanged();
    }

    @Test
    void refusesWhenThereIsNoServerToAsk() {
        dns.disconnected.addAll(List.of("wifi", "eth"));

        assertThrows(IOException.class, create()::start);
        assertNothingChanged();
    }

    @Test
    void restoresSystemDnsWhileServerStillAnswers() throws Exception {
        create().start();
        List<InetSocketAddress> addresses = blocker.boundAddresses();
        dns.beforeRestore = () -> ask(addresses);

        blocker.close();
        assertEquals(before, dns.adapters); // błąd z ask() zostawiłby niezmienione karty
        assertThrows(IOException.class, () -> ask(addresses));
    }

    @Test
    void stopsServerEvenWhenRestoreFails() throws Exception {
        create().start();
        List<InetSocketAddress> addresses = blocker.boundAddresses();
        dns.failingRestore.add("wifi");

        assertThrows(IOException.class, blocker::close);
        assertThrows(IOException.class, () -> ask(addresses));
    }

    @Test
    void ctrlCWhileLoadingListCancelsStart() {
        list = () -> {
            blocker.close();
            return new Blocklist(new HashDomainSet(Set.of()), new HashDomainSet(Set.of()));
        };
        assertThrows(IllegalStateException.class, create()::start);
        assertNothingChanged();
    }

    /** W trybie testowym nie ma DnsSwitcher, który też odmawia po zamknięciu, więc pilnuje tego sam Blocker. */
    @Test
    void ctrlCWhileLoadingListOpensNoPorts() {
        list = () -> {
            blocker.close();
            return new Blocklist(new HashDomainSet(Set.of()), new HashDomainSet(Set.of()));
        };
        assertThrows(IllegalStateException.class,
                create(false, 0, 0, List.of(InetAddress.ofLiteral("9.9.9.9")))::start);
        assertEquals(List.of(), blocker.boundAddresses());
    }

    @Test
    void ctrlCDuringTestQueryCancelsStart() {
        upstream = (packet, query, tcp) -> {
            blocker.close();
            return ResponseBuilder.blocked(packet, query);
        };
        assertThrows(Exception.class, create()::start);
        assertNothingChanged();
    }

    private static void ask(List<InetSocketAddress> servers) throws IOException {
        byte[] packet = Blocker.TEST_QUERY.clone();
        try {
            new NetworkUpstream(servers.subList(0, 1), Duration.ofMillis(300))
                    .query(packet, DnsParser.parseQuery(packet), false);
        } catch (dnsblocker.protocol.MalformedPacketException e) {
            throw new AssertionError(e);
        }
    }
}
