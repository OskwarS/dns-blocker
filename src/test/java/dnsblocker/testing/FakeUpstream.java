package dnsblocker.testing;

import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.MalformedPacketException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;

/** Fałszywy serwer nadrzędny: na każde pytanie odpowiada adresem 1.2.3.4 albo psuje odpowiedź na życzenie. */
public final class FakeUpstream implements AutoCloseable {
    public enum Behavior {
        ANSWER, SILENT, WRONG_ID_THEN_ANSWER, WRONG_QUESTION_THEN_ANSWER, GARBAGE_THEN_ANSWER
    }

    private final DatagramSocket socket;
    private final ServerSocket tcpSocket;
    private final Queue<Behavior> script;
    private final Duration delay;
    private final List<Integer> receivedIds = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger tcpQueries = new AtomicInteger();
    private volatile int recordsPerAnswer = 1;

    /** Kolejne zapytania dostają kolejne zachowania; po ich wyczerpaniu serwer odpowiada normalnie. */
    public FakeUpstream(Duration delay, Behavior... script) throws IOException {
        this.delay = delay;
        this.script = new ArrayDeque<>(List.of(script));
        // Port wolny dla UDP bywa zajęty dla TCP, więc w razie potrzeby losujemy ponownie.
        DatagramSocket udp = null;
        ServerSocket tcp = null;
        while (tcp == null) {
            udp = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            try {
                tcp = new ServerSocket(udp.getLocalPort(), 50, InetAddress.getLoopbackAddress());
            } catch (BindException e) {
                udp.close();
            }
        }
        this.socket = udp;
        this.tcpSocket = tcp;
        Thread.ofPlatform().daemon().start(this::receiveLoop);
        Thread.ofPlatform().daemon().start(this::acceptLoop);
    }

    public FakeUpstream(Behavior... script) throws IOException {
        this(Duration.ZERO, script);
    }

    public InetSocketAddress address() {
        return (InetSocketAddress) socket.getLocalSocketAddress();
    }

    public List<Integer> receivedIds() {
        return receivedIds;
    }

    public int tcpQueries() {
        return tcpQueries.get();
    }

    /** Jeden rekord zajmuje 16 bajtów. */
    public void recordsPerAnswer(int records) {
        recordsPerAnswer = records;
    }

    private void acceptLoop() {
        while (!tcpSocket.isClosed()) {
            try {
                Socket connection = tcpSocket.accept();
                Thread.startVirtualThread(() -> respondTcp(connection));
            } catch (IOException e) {
                // Zamknięcie pod koniec testu.
            }
        }
    }

    private void respondTcp(Socket connection) {
        try (connection) {
            DataInputStream input = new DataInputStream(connection.getInputStream());
            byte[] query = input.readNBytes(input.readUnsignedShort());
            tcpQueries.incrementAndGet();
            Behavior behavior = nextBehavior();
            Thread.sleep(delay);
            if (behavior == Behavior.SILENT) {
                input.read(); // czeka, aż klient zrezygnuje
                return;
            }
            byte[] answer = answer(query, recordsPerAnswer);
            if (behavior == Behavior.WRONG_ID_THEN_ANSWER) {
                answer[0] ^= 1;
            }
            DataOutputStream output = new DataOutputStream(connection.getOutputStream());
            output.writeShort(answer.length);
            output.write(answer);
        } catch (IOException | InterruptedException e) {
            // Klient zamknął połączenie.
        }
    }

    private synchronized Behavior nextBehavior() {
        return script.isEmpty() ? Behavior.ANSWER : script.remove();
    }

    private void receiveLoop() {
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(new byte[4096], 4096);
            try {
                socket.receive(packet);
            } catch (IOException e) {
                continue;
            }
            byte[] query = Arrays.copyOf(packet.getData(), packet.getLength());
            receivedIds.add(ByteBuffer.wrap(query).getShort(0) & 0xFFFF);
            Behavior behavior = nextBehavior();
            Thread.startVirtualThread(() -> respond(query, packet, behavior));
        }
    }

    private void respond(byte[] query, DatagramPacket packet, Behavior behavior) {
        try {
            Thread.sleep(delay);
            byte[] answer = answer(query, recordsPerAnswer);
            byte[] broken = answer.clone();
            switch (behavior) {
                case SILENT -> {
                    return;
                }
                case WRONG_ID_THEN_ANSWER -> broken[0] ^= 1;
                case WRONG_QUESTION_THEN_ANSWER -> broken[13] ^= 1; // pierwsza litera nazwy
                case GARBAGE_THEN_ANSWER -> broken = Arrays.copyOf(broken, 20);
                case ANSWER -> broken = null;
            }
            if (broken != null) {
                broken[broken.length - 1] = 99;
                socket.send(new DatagramPacket(broken, broken.length, packet.getSocketAddress()));
            }
            socket.send(new DatagramPacket(answer, answer.length, packet.getSocketAddress()));
        } catch (IOException | InterruptedException e) {
            // Gniazdo zamknięte pod koniec testu.
        }
    }

    /** Odpowiedź 1.2.3.4 z TTL 300. */
    public static byte[] answer(byte[] query) {
        return answer(query, 1);
    }

    public static byte[] answer(byte[] query, int records) {
        int questionEnd;
        try {
            questionEnd = DnsParser.parseQuery(query).questionEnd();
        } catch (MalformedPacketException e) {
            throw new IllegalArgumentException(e);
        }
        byte[] record = Packets.bytes("c00c 0001 0001 0000012c 0004 01020304");
        ByteBuffer response = ByteBuffer.allocate(questionEnd + records * record.length);
        response.put(query, 0, questionEnd);
        for (int i = 0; i < records; i++) {
            response.put(record);
        }
        response.put(2, (byte) (query[2] | 0x80)); // QR
        response.put(3, (byte) (query[3] | 0x80)); // RA
        response.putShort(6, (short) records);
        response.putShort(10, (short) 0); // bez OPT z zapytania
        return response.array();
    }

    @Override
    public void close() {
        socket.close();
        try {
            tcpSocket.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
