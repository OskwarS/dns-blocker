package dnsblocker.testing;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;

/** Fałszywy serwer nadrzędny: na każde pytanie odpowiada adresem 1.2.3.4 albo psuje odpowiedź na życzenie. */
public final class FakeUpstream implements AutoCloseable {
    public enum Behavior {
        ANSWER, SILENT, WRONG_ID_THEN_ANSWER, WRONG_QUESTION_THEN_ANSWER, GARBAGE_THEN_ANSWER
    }

    private final DatagramSocket socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
    private final Queue<Behavior> script;
    private final Duration delay;
    private final List<Integer> receivedIds = new CopyOnWriteArrayList<>();

    /** Kolejne zapytania dostają kolejne zachowania; po ich wyczerpaniu serwer odpowiada normalnie. */
    public FakeUpstream(Duration delay, Behavior... script) throws IOException {
        this.delay = delay;
        this.script = new ArrayDeque<>(List.of(script));
        Thread.ofPlatform().daemon().start(this::receiveLoop);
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
            Behavior behavior = script.isEmpty() ? Behavior.ANSWER : script.remove();
            Thread.startVirtualThread(() -> respond(query, packet, behavior));
        }
    }

    private void respond(byte[] query, DatagramPacket packet, Behavior behavior) {
        try {
            Thread.sleep(delay);
            byte[] answer = answer(query);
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

    /** Odpowiedź 1.2.3.4 z TTL 300 na zapytanie bez EDNS. */
    public static byte[] answer(byte[] query) {
        byte[] record = Packets.bytes("c00c 0001 0001 0000012c 0004 01020304");
        byte[] response = Arrays.copyOf(query, query.length + record.length);
        System.arraycopy(record, 0, response, query.length, record.length);
        response[2] |= (byte) 0x80; // QR
        response[3] |= (byte) 0x80; // RA
        response[7] = 1;
        return response;
    }

    @Override
    public void close() {
        socket.close();
    }
}
