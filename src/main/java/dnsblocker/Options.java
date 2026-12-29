package dnsblocker;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/** Ustawienia z wiersza poleceń. */
public record Options(Command command, boolean systemDns, int port, List<InetAddress> upstreams, URI list, int panelPort) {
    public enum Command { START, RESTORE, CHECK }

    public static final String USAGE = """
            Użycie:
              dns-blocker start [--upstream ADRES_IP]... [--panel-port PORT] [--list ADRES_URL]
              dns-blocker start --no-system-dns --upstream ADRES_IP... [--port PORT]   (bez zmian w Windows)
              dns-blocker restore   przywraca DNS po awarii
              dns-blocker check     pokazuje port 53 i ustawienia kart""";
    public static final URI DEFAULT_LIST =
            URI.create("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts");
    private static final int DNS_PORT = 53;
    private static final int DEFAULT_PANEL_PORT = 8080;

    public static Options parse(String... args) {
        Command command = parseCommand(args);
        if (command != Command.START) {
            if (args.length > 1) {
                throw new IllegalArgumentException("Polecenie " + args[0] + " nie ma opcji");
            }
            return new Options(command, true, DNS_PORT, List.of(), DEFAULT_LIST, DEFAULT_PANEL_PORT);
        }
        int port = DNS_PORT;
        int panelPort = DEFAULT_PANEL_PORT;
        URI list = DEFAULT_LIST;
        boolean systemDns = true;
        List<InetAddress> upstreams = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--no-system-dns" -> systemDns = false;
                case "--port" -> port = parsePort(valueAfter(args, i++));
                case "--panel-port" -> panelPort = parsePort(valueAfter(args, i++));
                case "--upstream" -> upstreams.add(parseUpstream(valueAfter(args, i++)));
                case "--list" -> list = parseHttpUrl(valueAfter(args, i++));
                default -> throw new IllegalArgumentException("Nieznana opcja: " + args[i]);
            }
        }
        if (systemDns && port != DNS_PORT) {
            throw new IllegalArgumentException("Windows pyta tylko na porcie 53; inny port wymaga --no-system-dns");
        }
        if (!systemDns && upstreams.isEmpty()) {
            throw new IllegalArgumentException("Podaj serwer nadrzędny: --upstream ADRES_IP");
        }
        return new Options(command, systemDns, port, List.copyOf(upstreams), list, panelPort);
    }

    private static Command parseCommand(String[] args) {
        return switch (args.length == 0 ? "" : args[0]) {
            case "start" -> Command.START;
            case "restore" -> Command.RESTORE;
            case "check" -> Command.CHECK;
            default -> throw new IllegalArgumentException("Podaj polecenie: start, restore albo check");
        };
    }

    /** ofLiteral przyjmuje tylko adres IP. Nazwę trzeba by zamienić przez DNS, którym sami jesteśmy. */
    private static InetAddress parseUpstream(String text) {
        InetAddress address = InetAddress.ofLiteral(text);
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()) {
            throw new IllegalArgumentException("Bloker nie może przekazywać zapytań sam do siebie: " + text);
        }
        return address;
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
