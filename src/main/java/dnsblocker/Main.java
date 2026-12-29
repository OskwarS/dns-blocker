package dnsblocker;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.blocklist.BlocklistLoader;
import dnsblocker.upstream.NetworkUpstream;
import dnsblocker.upstream.Upstream;
import dnsblocker.windows.DnsSwitcher;
import dnsblocker.windows.PortOwner;
import dnsblocker.windows.PowerShellSystemDns;
import dnsblocker.windows.ProcessRunner;
import dnsblocker.windows.StateFile;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class Main {
    private static final int DNS_PORT = 53;
    private static final Duration UPSTREAM_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration COMMAND_LIMIT = Duration.ofSeconds(10);

    private final Path dataDir = Path.of(System.getProperty("dnsblocker.data", "data"));
    private final StateFile state = new StateFile(dataDir.resolve("dns-state.properties"));
    private final Path lockFile = dataDir.resolve("dns-blocker.lock");
    private final ProcessRunner runner = new ProcessRunner(COMMAND_LIMIT);
    private final PowerShellSystemDns dns = new PowerShellSystemDns(runner);
    private final PortOwner portOwner = new PortOwner(runner);

    private Main() {
    }

    public static void main(String[] args) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(Options.USAGE);
            System.exit(2);
            return;
        }
        try {
            Main main = new Main();
            switch (options.command()) {
                case START -> main.start(options);
                case RESTORE -> main.restore();
                case CHECK -> System.out.print(
                        SystemCheck.describe(main.dns, main.portOwner, main.state, main.dns.isAdministrator()));
            }
        } catch (IOException | RuntimeException e) {
            printFailure(e);
            System.exit(1); // uruchamia też sprzątanie zarejestrowane w start()
        }
    }

    private void start(Options options) throws IOException {
        if (options.systemDns()) {
            requireAdministrator();
        }
        Blocker blocker = new Blocker(options, dns, state, lockFile, portOwner,
                () -> loadBlocklist(options.list()), Main::connect, System.out);
        // Rejestrujemy sprzątanie przed startem, bo Ctrl+C może przyjść w każdej chwili.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                blocker.close();
            } catch (IOException | RuntimeException e) {
                printFailure(e);
            }
        }));
        blocker.start();
        System.out.println("Serwer działa na 127.0.0.1 i ::1, port " + options.port() + ".");
        System.out.println(options.systemDns()
                ? "Windows korzysta teraz z blokera. Kończ klawiszami Ctrl+C; wtedy wróci poprzedni DNS."
                : "Tryb testowy: ustawienia Windows bez zmian. Ctrl+C kończy pracę.");
        System.out.println("Panel: http://127.0.0.1:" + options.panelPort());
    }

    private void restore() throws IOException {
        requireAdministrator();
        try (DnsSwitcher switcher = DnsSwitcher.open(dns, state, lockFile)) {
            System.out.println(switcher.restore()
                    ? "Przywrócono poprzednie ustawienia DNS."
                    : "Nie ma zapisanych ustawień do przywrócenia.");
        }
    }

    private void requireAdministrator() throws IOException {
        if (!dns.isAdministrator()) {
            throw new IOException("Zmiana DNS wymaga uprawnień administratora."
                    + " Otwórz terminal poleceniem „Uruchom jako administrator” i spróbuj ponownie.");
        }
    }

    private Blocklist loadBlocklist(URI url) throws IOException {
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            return new BlocklistLoader(client, dataDir).load(url, dataDir.resolve("allow.txt"));
        }
    }

    private static Upstream connect(List<InetAddress> servers) {
        return new NetworkUpstream(
                servers.stream().map(address -> new InetSocketAddress(address, DNS_PORT)).toList(), UPSTREAM_TIMEOUT);
    }

    private static void printFailure(Exception e) {
        System.err.println(e.getMessage());
        for (Throwable cause : e.getSuppressed()) {
            System.err.println("  " + cause.getMessage());
        }
    }
}
