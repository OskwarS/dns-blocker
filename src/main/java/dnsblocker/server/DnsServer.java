package dnsblocker.server;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.LongAdder;

/**
 * Nasłuchuje na UDP i TCP. Zwykłe wątki tylko odbierają pakiety i połączenia,
 * a każde zapytanie UDP i każde połączenie TCP obsługuje osobny wątek wirtualny.
 */
public final class DnsServer implements AutoCloseable {
    private static final int MAX_UDP_QUERY_LENGTH = 4096;
    private static final int TCP_BACKLOG = 50;

    private final QueryHandler handler;
    private final List<InetSocketAddress> addresses;
    private final Duration tcpIdleLimit;
    private final Semaphore freeSlots;
    private final LongAdder dropped = new LongAdder();
    private final List<DatagramSocket> udpSockets = new ArrayList<>();
    private final List<ServerSocket> tcpSockets = new ArrayList<>();
    private final ExecutorService workers;

    /** @param maxConcurrent ile zapytań, łącznie z UDP i TCP, może być obsługiwanych naraz */
    public DnsServer(QueryHandler handler, List<InetSocketAddress> addresses, int maxConcurrent) {
        this(handler, addresses, maxConcurrent, Duration.ofSeconds(10));
    }

    /** Pozwala porównać wątki wirtualne ze zwykłą pulą. Serwer przejmuje workers i sam je zamknie. */
    public DnsServer(QueryHandler handler, List<InetSocketAddress> addresses, int maxConcurrent,
            ExecutorService workers) {
        this(handler, addresses, maxConcurrent, Duration.ofSeconds(10), workers);
    }

    DnsServer(QueryHandler handler, List<InetSocketAddress> addresses, int maxConcurrent, Duration tcpIdleLimit) {
        this(handler, addresses, maxConcurrent, tcpIdleLimit, Executors.newVirtualThreadPerTaskExecutor());
    }

    private DnsServer(QueryHandler handler, List<InetSocketAddress> addresses, int maxConcurrent,
            Duration tcpIdleLimit, ExecutorService workers) {
        this.workers = workers;
        this.handler = handler;
        this.addresses = List.copyOf(addresses);
        this.freeSlots = new Semaphore(maxConcurrent);
        this.tcpIdleLimit = tcpIdleLimit;
    }

    /** Otwiera wszystkie porty albo żadnego. */
    public void start() throws IOException {
        try {
            for (InetSocketAddress address : addresses) {
                DatagramSocket udp = new DatagramSocket(address);
                udpSockets.add(udp);
                // Port z UDP, a nie z address, bo tam mogło być 0, czyli „dowolny wolny”.
                tcpSockets.add(new ServerSocket(udp.getLocalPort(), TCP_BACKLOG, address.getAddress()));
            }
        } catch (IOException e) {
            close();
            throw e;
        }
        udpSockets.forEach(socket -> Thread.ofPlatform().name("dns-udp").start(() -> receiveLoop(socket)));
        tcpSockets.forEach(socket -> Thread.ofPlatform().name("dns-tcp").start(() -> acceptLoop(socket)));
    }

    /** Rzeczywiste adresy; przydatne, gdy podano port 0. */
    public List<InetSocketAddress> boundAddresses() {
        return udpSockets.stream().map(socket -> (InetSocketAddress) socket.getLocalSocketAddress()).toList();
    }

    /** Liczba zapytań odrzuconych z powodu limitu. */
    public long droppedCount() {
        return dropped.sum();
    }

    private void receiveLoop(DatagramSocket socket) {
        byte[] buffer = new byte[MAX_UDP_QUERY_LENGTH];
        while (!socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
                if (!takeSlot()) {
                    continue; // bez odpowiedzi: klient DNS sam ponowi pytanie
                }
                // Kopia jest konieczna: następny pakiet nadpisze ten sam bufor.
                byte[] query = Arrays.copyOf(buffer, packet.getLength());
                InetSocketAddress client = (InetSocketAddress) packet.getSocketAddress();
                workers.execute(() -> answerUdp(socket, query, client));
            } catch (IOException | RejectedExecutionException e) {
                logUnlessClosed(socket.isClosed(), e);
            }
        }
    }

    private void answerUdp(DatagramSocket socket, byte[] query, InetSocketAddress client) {
        try {
            Optional<byte[]> response = handler.handle(query, false);
            if (response.isPresent()) {
                socket.send(new DatagramPacket(response.get(), response.get().length, client));
            }
        } catch (IOException | RuntimeException e) {
            logUnlessClosed(socket.isClosed(), e);
        } finally {
            freeSlots.release();
        }
    }

    private void acceptLoop(ServerSocket socket) {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                workers.execute(() -> serveTcp(client));
            } catch (IOException | RejectedExecutionException e) {
                logUnlessClosed(socket.isClosed(), e);
            }
        }
    }

    /** W TCP każdy komunikat poprzedzają dwa bajty z jego długością, bo TCP to strumień bez granic. */
    private void serveTcp(Socket client) {
        try (client) {
            client.setSoTimeout((int) tcpIdleLimit.toMillis());
            DataInputStream input = new DataInputStream(client.getInputStream());
            while (true) {
                byte[] query = new byte[input.readUnsignedShort()];
                input.readFully(query);
                Optional<byte[]> response = answerTcp(query);
                if (response.isEmpty()) {
                    return;
                }
                byte[] message = response.get();
                // Długość i treść jednym zapisem, żeby nie poszły w dwóch pakietach.
                client.getOutputStream().write(ByteBuffer.allocate(2 + message.length)
                        .putShort((short) message.length).put(message).array());
            }
        } catch (IOException e) {
            // Klient skończył, zamilkł albo zerwał połączenie; nie dotyczy to innych.
        } catch (RuntimeException e) {
            logUnlessClosed(false, e);
        }
    }

    /** Miejsce zajmujemy na czas zapytania, a nie połączenia, więc bezczynny klient niczego nie blokuje. */
    private Optional<byte[]> answerTcp(byte[] query) {
        if (!takeSlot()) {
            return Optional.empty();
        }
        try {
            return handler.handle(query, true);
        } finally {
            freeSlots.release();
        }
    }

    private boolean takeSlot() {
        if (freeSlots.tryAcquire()) {
            return true;
        }
        dropped.increment();
        return false;
    }

    private static void logUnlessClosed(boolean closed, Exception e) {
        if (!closed) {
            System.err.println("Błąd serwera: " + e);
        }
    }

    @Override
    public void close() {
        udpSockets.forEach(DatagramSocket::close);
        for (ServerSocket socket : tcpSockets) {
            try {
                socket.close();
            } catch (IOException e) {
                logUnlessClosed(false, e);
            }
        }
        workers.shutdownNow(); // przerywa wątki czekające na sieć
    }
}
