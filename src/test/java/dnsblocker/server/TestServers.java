package dnsblocker.server;

import java.io.IOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/** Uruchamianie serwera na wolnym porcie i zadawanie mu pytań. */
final class TestServers {
    private TestServers() {
    }

    static DnsServer start(QueryHandler handler, String address, int maxConcurrent, Duration tcpIdleLimit)
            throws IOException {
        while (true) {
            DnsServer server = new DnsServer(
                    handler, List.of(new InetSocketAddress(address, 0)), maxConcurrent, tcpIdleLimit);
            try {
                server.start();
                return server;
            } catch (BindException e) {
                // Port wylosowany dla UDP jest zajęty dla TCP; próbujemy z następnym.
            }
        }
    }

    static byte[] askUdp(DnsServer server, byte[] query, int timeoutMillis) throws IOException {
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(timeoutMillis);
            client.send(new DatagramPacket(query, query.length, server.boundAddresses().getFirst()));
            DatagramPacket answer = new DatagramPacket(new byte[4096], 4096);
            client.receive(answer);
            return Arrays.copyOf(answer.getData(), answer.getLength());
        }
    }
}
