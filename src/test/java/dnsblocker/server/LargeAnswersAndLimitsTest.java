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
import dnsblocker.stats.Stats;
import dnsblocker.testing.FakeUpstream;
import dnsblocker.upstream.NetworkUpstream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LargeAnswersAndLimitsTest {
    private static final byte[] QUERY = bytes("1234 0100 0001 0000 0000 0000", EXAMPLE_COM, A_IN);
    private static final byte[] QUERY_WITH_LIMIT_1232 =
            bytes("1234 0100 0001 0000 0000 0001", EXAMPLE_COM, A_IN, "00 0029 04d0 00000000 0000");
    private static final byte[] TRUNCATED = bytes("1234 8380 0001 0000 0000 0000", EXAMPLE_COM, A_IN);

    @Test
    void truncatesUdpAnswerAboveClientLimitAlsoFromCache() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000)) {
            upstream.recordsPerAnswer(61); // 1005 bajtów

            assertArrayEquals(TRUNCATED, TestServers.askUdp(server, QUERY, 5000));
            assertArrayEquals(TRUNCATED, TestServers.askUdp(server, QUERY, 5000));
            assertEquals(1, upstream.receivedIds().size());
        }
    }

    @Test
    void sendsWholeUdpAnswerWithinClientLimit() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(); DnsServer server = start(upstream, 1000)) {
            upstream.recordsPerAnswer(61);

            assertArrayEquals(FakeUpstream.answer(QUERY_WITH_LIMIT_1232, 61),
                    TestServers.askUdp(server, QUERY_WITH_LIMIT_1232, 5000));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void answersSeveralLargeQueriesInOneTcpConnection(String address) throws Exception {
        try (FakeUpstream upstream = new FakeUpstream();
                DnsServer server = start(upstream, address, 1000, Duration.ofSeconds(10));
                Socket client = connect(server)) {
            upstream.recordsPerAnswer(186); // 3005 bajtów
            for (int i = 0; i < 3; i++) {
                send(client, QUERY);
                assertArrayEquals(FakeUpstream.answer(QUERY, 186), receive(client));
            }
            assertEquals(1, upstream.tcpQueries()); // pierwsze po TCP, reszta z cache
        }
    }

    @Test
    void readsTcpQuerySplitIntoPieces() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream();
                DnsServer server = start(upstream, 1000);
                Socket client = connect(server)) {
            byte[] message = withLength(QUERY);
            OutputStream output = client.getOutputStream();
            client.setTcpNoDelay(true);
            for (int[] piece : new int[][] {{0, 1}, {1, 10}, {11, message.length - 11}}) {
                output.write(message, piece[0], piece[1]);
                Thread.sleep(30);
            }
            assertArrayEquals(FakeUpstream.answer(QUERY), receive(client));
        }
    }

    @Test
    void closesIdleTcpConnection() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream();
                DnsServer server = start(upstream, "127.0.0.1", 1000, Duration.ofMillis(200));
                Socket client = connect(server)) {
            assertEquals(-1, client.getInputStream().read());
        }
    }

    @Test
    void dropsQueriesAboveLimitAndRecovers() throws Exception {
        try (FakeUpstream upstream = new FakeUpstream(Duration.ofMillis(400));
                DnsServer server = start(upstream, 2);
                DatagramSocket first = new DatagramSocket();
                DatagramSocket second = new DatagramSocket();
                DatagramSocket third = new DatagramSocket();
                Socket tcp = connect(server)) {
            send(first, server, query("61"));
            send(second, server, query("62"));
            send(third, server, query("63"));
            Thread.sleep(50);
            send(tcp, query("64")); // limit jest wspólny dla UDP i TCP

            assertEquals(-1, tcp.getInputStream().read());
            receive(first);
            receive(second);
            third.setSoTimeout(100);
            assertThrows(SocketTimeoutException.class, () -> receive(third));
            assertEquals(2, server.droppedCount());

            for (int i = 0; i < 5; i++) { // więcej niż limit, więc miejsca muszą wracać
                assertTrue(TestServers.askUdp(server, query("61"), 5000).length > 0);
            }
            assertEquals(2, server.droppedCount());
        }
    }

    private static DnsServer start(FakeUpstream upstream, int maxConcurrent) throws IOException {
        return start(upstream, "127.0.0.1", maxConcurrent, Duration.ofSeconds(10));
    }

    private static DnsServer start(FakeUpstream upstream, String address, int maxConcurrent, Duration tcpIdleLimit)
            throws IOException {
        Blocklist empty = new Blocklist(new HashDomainSet(Set.of()), new HashDomainSet(Set.of()));
        QueryHandler handler = new QueryHandler(empty, new DnsCache(100, InstantSource.system()),
                new NetworkUpstream(List.of(upstream.address()), Duration.ofSeconds(1)),
                new Stats(InstantSource.system()), new BypassCheck());
        return TestServers.start(handler, address, maxConcurrent, tcpIdleLimit);
    }

    private static byte[] query(String letter) {
        return bytes("1234 0100 0001 0000 0000 0000", "01", letter, EXAMPLE_COM, A_IN);
    }

    private static Socket connect(DnsServer server) throws IOException {
        InetSocketAddress address = server.boundAddresses().getFirst();
        Socket socket = new Socket(address.getAddress(), address.getPort());
        socket.setSoTimeout(5000);
        return socket;
    }

    private static byte[] withLength(byte[] message) {
        return ByteBuffer.allocate(2 + message.length).putShort((short) message.length).put(message).array();
    }

    private static void send(Socket socket, byte[] query) throws IOException {
        socket.getOutputStream().write(withLength(query));
    }

    private static byte[] receive(Socket socket) throws IOException {
        DataInputStream input = new DataInputStream(socket.getInputStream());
        return input.readNBytes(input.readUnsignedShort());
    }

    private static void send(DatagramSocket socket, DnsServer server, byte[] query) throws IOException {
        socket.setSoTimeout(5000);
        socket.send(new DatagramPacket(query, query.length, server.boundAddresses().getFirst()));
    }

    private static void receive(DatagramSocket socket) throws IOException {
        socket.receive(new DatagramPacket(new byte[4096], 4096));
    }
}
