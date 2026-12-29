package dnsblocker;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** Ustawienia z wiersza poleceń. */
public record Options(int port, List<InetAddress> upstreams, URI list, int panelPort) {
    public static final String USAGE =
            "Użycie: dns-blocker start --no-system-dns --upstream ADRES_IP [--upstream ADRES_IP] [--port PORT] [--panel-port PORT] [--list ADRES_URL]";
    public static final URI DEFAULT_LIST =
            URI.create("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts");
    private static final int DNS_PORT = 53;
    private static final int DEFAULT_PANEL_PORT = 8080;

    public static Options parse(String... args) {
        if (args.length == 0 || !args[0].equals("start")) {
            throw new IllegalArgumentException("Podaj polecenie start");
        }
        int port = DNS_PORT;
        int panelPort = DEFAULT_PANEL_PORT;
        URI list = DEFAULT_LIST;
        boolean noSystemDns = false;
        List<InetAddress> upstreams = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--no-system-dns" -> noSystemDns = true;
                case "--port" -> port = parsePort(valueAfter(args, i++));
                case "--panel-port" -> panelPort = parsePort(valueAfter(args, i++));
                // ofLiteral przyjmuje tylko adres IP. Nazwę trzeba by zamienić przez DNS, którym sami jesteśmy.
                case "--upstream" -> upstreams.add(InetAddress.ofLiteral(valueAfter(args, i++)));
                case "--list" -> list = parseHttpUrl(valueAfter(args, i++));
                default -> throw new IllegalArgumentException("Nieznana opcja: " + args[i]);
            }
        }
        if (!noSystemDns) {
            throw new IllegalArgumentException("Zmiana DNS w Windows jeszcze nie działa; dodaj --no-system-dns");
        }
        if (upstreams.isEmpty()) {
            throw new IllegalArgumentException("Podaj serwer nadrzędny: --upstream ADRES_IP");
        }
        return new Options(port, List.copyOf(upstreams), list, panelPort);
    }

    private static String valueAfter(String[] args, int index) {
        if (index + 1 >= args.length) {
            throw new IllegalArgumentException("Brak wartości po " + args[index]);
        }
        return args[index + 1];
    }

    private static URI parseHttpUrl(String text) {
        URI url = URI.create(text);
        if (url.getHost() == null || !("https".equals(url.getScheme()) || "http".equals(url.getScheme()))) {
            throw new IllegalArgumentException("Lista musi mieć adres http lub https: " + text);
        }
        return url;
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
