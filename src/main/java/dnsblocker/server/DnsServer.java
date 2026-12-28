package dnsblocker.server;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Nasłuchuje na UDP. Jeden zwykły wątek na gniazdo tylko odbiera pakiety,
 * a każde zapytanie obsługuje osobny wątek wirtualny.
 */
public final class DnsServer implements AutoCloseable {
    private static final int MAX_QUERY_LENGTH = 4096;

    private final QueryHandler handler;
    private final List<InetSocketAddress> addresses;
    private final List<DatagramSocket> sockets = new ArrayList<>();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public DnsServer(QueryHandler handler, List<InetSocketAddress> addresses) {
        this.handler = handler;
        this.addresses = List.copyOf(addresses);
    }

    /** Otwiera wszystkie porty albo żadnego. */
    public void start() throws IOException {
        try {
            for (InetSocketAddress address : addresses) {
                sockets.add(new DatagramSocket(address));
            }
        } catch (IOException e) {
            close();
            throw e;
        }
        for (DatagramSocket socket : sockets) {
            Thread.ofPlatform().name("dns-udp-" + socket.getLocalAddress().getHostAddress())
                    .start(() -> receiveLoop(socket));
        }
    }

    /** Rzeczywiste adresy; przydatne, gdy podano port 0, czyli „dowolny wolny”. */
    public List<InetSocketAddress> boundAddresses() {
        return sockets.stream().map(socket -> (InetSocketAddress) socket.getLocalSocketAddress()).toList();
    }

    private void receiveLoop(DatagramSocket socket) {
        byte[] buffer = new byte[MAX_QUERY_LENGTH];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
                // Kopia jest konieczna: następny pakiet nadpisze ten sam bufor.
                byte[] query = Arrays.copyOf(buffer, packet.getLength());
                InetSocketAddress client = (InetSocketAddress) packet.getSocketAddress();
                workers.execute(() -> answer(socket, query, client));
            } catch (IOException | RejectedExecutionException e) {
                if (!socket.isClosed()) {
                    System.err.println("Błąd odbierania: " + e);
                }
            }
        }
    }

    private void answer(DatagramSocket socket, byte[] query, InetSocketAddress client) {
        try {
            Optional<byte[]> response = handler.handle(query);
            if (response.isPresent()) {
                socket.send(new DatagramPacket(response.get(), response.get().length, client));
            }
        } catch (IOException | RuntimeException e) {
            if (!socket.isClosed()) {
                System.err.println("Błąd obsługi zapytania: " + e);
            }
        }
    }

    @Override
    public void close() {
        sockets.forEach(DatagramSocket::close);
        workers.shutdownNow(); // przerywa wątki czekające na serwer nadrzędny
    }
}
