package dnsblocker;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/** Ustawienia z wiersza poleceń. */
public record Options(int port, List<InetAddress> upstreams) {
    public static final String USAGE =
            "Użycie: dns-blocker start --no-system-dns --upstream ADRES_IP [--upstream ADRES_IP] [--port PORT]";
    private static final int DNS_PORT = 53;

    public static Options parse(String... args) {
        if (args.length == 0 || !args[0].equals("start")) {
            throw new IllegalArgumentException("Podaj polecenie start");
        }
        int port = DNS_PORT;
        boolean noSystemDns = false;
        List<InetAddress> upstreams = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--no-system-dns" -> noSystemDns = true;
                case "--port" -> port = parsePort(valueAfter(args, i++));
                // ofLiteral przyjmuje tylko adres IP. Nazwę trzeba by zamienić przez DNS, którym sami jesteśmy.
                case "--upstream" -> upstreams.add(InetAddress.ofLiteral(valueAfter(args, i++)));
                default -> throw new IllegalArgumentException("Nieznana opcja: " + args[i]);
            }
        }
        if (!noSystemDns) {
            throw new IllegalArgumentException("Zmiana DNS w Windows jeszcze nie działa; dodaj --no-system-dns");
        }
        if (upstreams.isEmpty()) {
            throw new IllegalArgumentException("Podaj serwer nadrzędny: --upstream ADRES_IP");
        }
        return new Options(port, List.copyOf(upstreams));
    }

    private static String valueAfter(String[] args, int index) {
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException("Brak wartości po " + args[index]);
        }
        return args[index + 1];
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // Wspólny komunikat niżej.
        }
        throw new IllegalArgumentException("Port musi być liczbą od 1 do 65535: " + text);
    }
}
