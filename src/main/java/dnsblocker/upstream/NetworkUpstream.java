package dnsblocker.upstream;

import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.protocol.DnsResponse;
import dnsblocker.protocol.MalformedPacketException;
import java.io.EOFException;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Pyta prawdziwy serwer DNS przez UDP albo TCP.
 *
 * <p>Każda próba UDP ma nowe gniazdo z losowym portem i losowy identyfikator. Ktoś, kto chce podrobić
 * odpowiedź, musi więc odgadnąć obie wartości, zanim przyjdzie ta prawdziwa.
 */
public final class NetworkUpstream implements Upstream {
    private static final int MIN_ATTEMPTS = 2;
    private static final int FLAG_RESPONSE = 0x8000;
    private static final int MIN_UDP_BUFFER = 4096;
    private static final int FIRST_DYNAMIC_PORT = 49152;
    private static final int PORT_LIMIT = 65536;
    private static final int PORT_DRAWS = 10;

    private final List<InetSocketAddress> servers;
    private final int attempts;
    /** Limit jednej próby. */
    private final Duration timeout;
    /** Serwer, który ostatnio odpowiedział. Dzięki temu niedziałający pierwszy nie opóźnia każdego pytania. */
    private volatile int preferred;
    private final SecureRandom random = new SecureRandom();

    /** @param timeout limit próby przy jednym lub dwóch serwerach; przy większej liczbie dzielimy ten sam łączny czas */
    public NetworkUpstream(List<InetSocketAddress> servers, Duration timeout) {
        if (servers.isEmpty()) {
            throw new IllegalArgumentException("Potrzebny jest co najmniej jeden serwer nadrzędny");
        }
        this.servers = List.copyOf(servers);
        this.attempts = Math.max(MIN_ATTEMPTS, servers.size());
        this.timeout = timeout.multipliedBy(MIN_ATTEMPTS).dividedBy(attempts);
    }

    @Override
    public byte[] query(byte[] query, DnsQuery parsed, boolean tcp) throws IOException {
        IOException failure = null;
        int first = preferred;
        for (int attempt = 0; attempt < attempts; attempt++) {
            int index = (first + attempt) % servers.size();
            InetSocketAddress server = servers.get(index);
            try {
                int id = random.nextInt(0x10000);
                byte[] outgoing = withId(query, id);
                byte[] response = tcp
                        ? exchangeTcp(server, outgoing, id, parsed)
                        : exchangeUdp(server, outgoing, id, parsed);
                preferred = index;
                return withId(response, parsed.id());
            } catch (IOException e) {
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                failure = e;
            }
        }
        throw failure;
    }

    private byte[] exchangeUdp(InetSocketAddress server, byte[] outgoing, int id, DnsQuery parsed)
            throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        try (DatagramSocket socket = openOnRandomPort()) {
            // Połączone gniazdo UDP przyjmuje pakiety tylko od tego jednego adresu.
            socket.connect(server);
            socket.send(new DatagramPacket(outgoing, outgoing.length));

            byte[] buffer = new byte[Math.max(MIN_UDP_BUFFER, parsed.udpPayloadSize())];
            while (true) {
                socket.setSoTimeout(millisUntil(deadline));
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                byte[] response = Arrays.copyOf(buffer, packet.getLength());
                if (isAnswerTo(response, id, parsed)) {
                    return response;
                }
            }
        }
    }

    private byte[] exchangeTcp(InetSocketAddress server, byte[] outgoing, int id, DnsQuery parsed)
            throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        try (Socket socket = new Socket()) {
            socket.connect(server, millisUntil(deadline));
            socket.getOutputStream().write(ByteBuffer.allocate(2 + outgoing.length)
                    .putShort((short) outgoing.length).put(outgoing).array());

            byte[] length = readFully(socket, 2, deadline);
            byte[] response = readFully(socket, ByteBuffer.wrap(length).getShort() & 0xFFFF, deadline);
            if (!isAnswerTo(response, id, parsed)) {
                throw new IOException("Odpowiedź TCP nie pasuje do pytania");
            }
            return response;
        }
    }

    /** Jeden odczyt z TCP może zwrócić tylko część danych, więc czytamy aż do skutku. */
    private static byte[] readFully(Socket socket, int length, long deadline) throws IOException {
        byte[] data = new byte[length];
        int filled = 0;
        while (filled < length) {
            socket.setSoTimeout(millisUntil(deadline));
            int count = socket.getInputStream().read(data, filled, length - filled);
            if (count == -1) {
                throw new EOFException("Serwer zamknął połączenie przed końcem odpowiedzi");
            }
            filled += count;
        }
        return data;
    }

    /** Limit dotyczy całej próby, więc kolejne odczyty nie przedłużają czekania. */
    private static int millisUntil(long deadline) throws SocketTimeoutException {
        long millis = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
        if (millis <= 0) {
            throw new SocketTimeoutException("Serwer nadrzędny nie odpowiedział na czas");
        }
        return (int) millis;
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
