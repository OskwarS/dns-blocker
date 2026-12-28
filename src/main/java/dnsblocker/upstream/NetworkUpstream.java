package dnsblocker.upstream;

import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.protocol.DnsResponse;
import dnsblocker.protocol.MalformedPacketException;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Pyta prawdziwy serwer DNS przez UDP.
 *
 * <p>Każda próba ma nowe gniazdo z losowym portem i losowy identyfikator. Ktoś, kto chce podrobić
 * odpowiedź, musi więc odgadnąć obie wartości, zanim przyjdzie ta prawdziwa.
 */
public final class NetworkUpstream implements Upstream {
    private static final int ATTEMPTS = 2;
    private static final int FLAG_RESPONSE = 0x8000;
    private static final int FIRST_DYNAMIC_PORT = 49152;
    private static final int PORT_LIMIT = 65536;
    private static final int PORT_DRAWS = 10;

    private final List<InetSocketAddress> servers;
    private final Duration timeout;
    private final SecureRandom random = new SecureRandom();

    public NetworkUpstream(List<InetSocketAddress> servers, Duration timeout) {
        if (servers.isEmpty()) {
            throw new IllegalArgumentException("Potrzebny jest co najmniej jeden serwer nadrzędny");
        }
        this.servers = List.copyOf(servers);
        this.timeout = timeout;
    }

    @Override
    public byte[] query(byte[] query, DnsQuery parsed) throws IOException {
        IOException failure = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            InetSocketAddress server = servers.get(attempt % servers.size());
            try {
                return exchange(server, query, parsed);
            } catch (IOException e) {
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                failure = e;
            }
        }
        throw failure;
    }

    private byte[] exchange(InetSocketAddress server, byte[] query, DnsQuery parsed) throws IOException {
        int upstreamId = random.nextInt(0x10000);
        byte[] outgoing = withId(query, upstreamId);

        try (DatagramSocket socket = openOnRandomPort()) {
            // Połączone gniazdo UDP przyjmuje pakiety tylko od tego jednego adresu.
            socket.connect(server);
            socket.send(new DatagramPacket(outgoing, outgoing.length));

            byte[] buffer = new byte[parsed.udpPayloadSize()];
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                // Limit dotyczy całej próby, więc śmieciowe pakiety nie przedłużają czekania.
                long millisLeft = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
                if (millisLeft <= 0) {
                    throw new SocketTimeoutException("Brak odpowiedzi od " + server);
                }
                socket.setSoTimeout((int) millisLeft);
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                byte[] response = Arrays.copyOf(buffer, packet.getLength());
                if (isAnswerTo(response, upstreamId, parsed)) {
                    return withId(response, parsed.id());
                }
            }
        }
    }

    private static boolean isAnswerTo(byte[] packet, int expectedId, DnsQuery query) {
        try {
            DnsResponse response = DnsParser.parseResponse(packet);
            return response.id() == expectedId
                    && (response.flags() & FLAG_RESPONSE) != 0
                    && response.question().equals(query.question());
        } catch (MalformedPacketException e) {
            return false;
        }
    }

    private static byte[] withId(byte[] packet, int id) {
        byte[] copy = packet.clone();
        ByteBuffer.wrap(copy).putShort(0, (short) id);
        return copy;
    }

    private DatagramSocket openOnRandomPort() throws SocketException {
        for (int i = 0; i < PORT_DRAWS; i++) {
            try {
                return new DatagramSocket(random.nextInt(FIRST_DYNAMIC_PORT, PORT_LIMIT));
            } catch (SocketException e) {
                // Port zajęty albo zarezerwowany przez Windows; losujemy następny.
            }
        }
        return new DatagramSocket(); // port wybiera system
    }
}
