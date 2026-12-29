package dnsblocker.windows;

import dnsblocker.windows.CommandRunner.Result;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Ustawienia DNS w Windows. Zmiany robi PowerShell, a pojedynczą kartę czytamy z rejestru, bo to
 * dużo szybsze i działa także dla karty odłączonej.
 *
 * <p>Polecenia działają z uprawnieniami administratora, a identyfikatory i adresy pochodzą z pliku,
 * który może zmienić zwykły program. Dlatego każda wartość musi pasować do ścisłego wzorca,
 * a nazwa karty nigdy nie trafia do polecenia.
 */
public final class PowerShellSystemDns implements SystemDns {
    private static final Pattern GUID = Pattern.compile("\\{[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}}");
    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f:.]+(%[0-9]+)?");
    private static final Pattern MANUAL_SERVERS = Pattern.compile("(?m)^\\s+NameServer\\s+REG_SZ[ \\t]*(.*)$");
    private static final String REGISTRY = "SYSTEM\\CurrentControlSet\\Services\\%s\\Parameters\\Interfaces\\";
    private static final String IPV4 = "Tcpip";
    private static final String IPV6 = "Tcpip6";

    private static final String WRAPPER = """
            $ErrorActionPreference = 'Stop'
            $ProgressPreference = 'SilentlyContinue'
            [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false
            try {
            %s
            } catch {
              [Console]::Error.WriteLine($_.Exception.Message)
              exit 1
            }
            """;

    /** Karty od najlepszej trasy do internetu, bo w tej kolejności będziemy pytać ich serwery. */
    private static final String LIST_ADAPTERS = """
            function Read-Manual($service, $guid) {
              $key = "HKLM:\\SYSTEM\\CurrentControlSet\\Services\\$service\\Parameters\\Interfaces\\$guid"
              $value = (Get-ItemProperty -LiteralPath $key -ErrorAction SilentlyContinue).NameServer
              if ($value) { ($value -split '[, ]+') -join ',' }
            }
            Get-NetAdapter | Where-Object Status -eq 'Up' | ForEach-Object {
              $index = $_.ifIndex
              $route = Get-NetRoute -InterfaceIndex $index -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue |
                Sort-Object RouteMetric | Select-Object -First 1
              $metric = if ($route) { $route.RouteMetric + $route.InterfaceMetric } else { [int]::MaxValue }
              $v4 = (Get-DnsClientServerAddress -InterfaceIndex $index -AddressFamily IPv4).ServerAddresses
              $v6 = (Get-DnsClientServerAddress -InterfaceIndex $index -AddressFamily IPv6).ServerAddresses |
                ForEach-Object { if ($_ -like 'fe80:*' -and $_ -notlike '*%*') { "$_%$index" } else { $_ } }
              [pscustomobject]@{ Metric = $metric; Line = (@('ADAPTER', $_.InterfaceGuid,
                (Read-Manual 'Tcpip' $_.InterfaceGuid), (Read-Manual 'Tcpip6' $_.InterfaceGuid),
                ($v4 -join ','), ($v6 -join ','), $_.Name) -join "`t") }
            } | Sort-Object Metric | ForEach-Object { [Console]::WriteLine($_.Line) }
            """;

    private final CommandRunner runner;
    private final String system32 = System.getenv("SystemRoot") + "\\System32\\";

    public PowerShellSystemDns(CommandRunner runner) {
        this.runner = runner;
    }

    /** Ten klucz rejestru może odczytać tylko administrator. */
    public boolean isAdministrator() throws IOException {
        return runner.run(List.of(system32 + "reg.exe", "query", "HKU\\S-1-5-19")).exitCode() == 0;
    }

    @Override
    public List<AdapterDns> activeAdapters() throws IOException {
        List<AdapterDns> adapters = new ArrayList<>();
        for (String line : powerShell(LIST_ADAPTERS).lines().toList()) {
            String[] fields = line.split("\t", 7);
            if (fields.length == 7 && fields[0].equals("ADAPTER")) {
                adapters.add(new AdapterDns(fields[1], fields[6],
                        servers(fields[2]), servers(fields[3]), servers(fields[4]), servers(fields[5])));
            }
        }
        return adapters;
    }

    @Override
    public Optional<AdapterDns> find(String id) throws IOException {
        requireGuid(id);
        Optional<List<String>> v4 = manualServers(IPV4, id);
        Optional<List<String>> v6 = manualServers(IPV6, id);
        if (v4.isEmpty() && v6.isEmpty()) {
            return Optional.empty();
        }
        List<String> manualV4 = v4.orElse(List.of());
        List<String> manualV6 = v6.orElse(List.of());
        return Optional.of(new AdapterDns(id, id, manualV4, manualV6, manualV4, manualV6));
    }

    /**
     * Pusty wynik, gdy rejestr na pewno nie zna karty. Sam błąd odczytu tego nie dowodzi, a po uznaniu
     * karty za usuniętą skasowalibyśmy zapis jej ustawień.
     */
    private Optional<List<String>> manualServers(String service, String id) throws IOException {
        String interfaces = "HKLM\\" + REGISTRY.formatted(service);
        Result result = runner.run(List.of(system32 + "reg.exe", "query", interfaces + id));
        if (result.exitCode() != 0) {
            Result all = runner.run(List.of(system32 + "reg.exe", "query",
                    interfaces.substring(0, interfaces.length() - 1)));
            if (all.exitCode() != 0 || all.output().toLowerCase(Locale.ROOT).contains(id.toLowerCase(Locale.ROOT))) {
                throw new IOException("Nie udało się odczytać z rejestru ustawień karty " + id);
            }
            return Optional.empty();
        }
        Matcher matcher = MANUAL_SERVERS.matcher(result.output());
        return Optional.of(matcher.find() ? servers(matcher.group(1)) : List.of());
    }

    @Override
    public void useLoopback(AdapterDns adapter) throws IOException {
        powerShell(findAdapter(adapter) + """
                if (-not $adapter) { throw 'Karta została odłączona' }
                Set-DnsClientServerAddress -InterfaceIndex $adapter.ifIndex -ServerAddresses '127.0.0.1','::1'
                """);
    }

    @Override
    public void restore(AdapterDns original) throws IOException {
        List<String> servers = new ArrayList<>(original.manualV4());
        servers.addAll(original.manualV6());
        for (String server : servers) {
            if (!isAddress(server)) {
                throw new IOException("Nieprawidłowy adres serwera DNS: " + server);
            }
        }
        String setManual = servers.isEmpty() ? "" :
                "  Set-DnsClientServerAddress -InterfaceIndex $adapter.ifIndex -ServerAddresses "
                        + servers.stream().map(server -> "'" + server + "'").collect(Collectors.joining(",")) + "\n";
        powerShell(findAdapter(original)
                + "if ($adapter) {\n"
                + "  Set-DnsClientServerAddress -InterfaceIndex $adapter.ifIndex -ResetServerAddresses\n"
                + setManual
                + "} else {\n"
                + writeRegistry(IPV4, original.id(), original.manualV4())
                + writeRegistry(IPV6, original.id(), original.manualV6())
                + "}\n");
    }

    private static boolean isAddress(String text) {
        try {
            return ADDRESS.matcher(text).matches() && InetAddress.ofLiteral(text) != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String findAdapter(AdapterDns adapter) throws IOException {
        requireGuid(adapter.id());
        return "$adapter = Get-NetAdapter -IncludeHidden | Where-Object InterfaceGuid -eq '" + adapter.id() + "'\n";
    }

    private static String writeRegistry(String service, String id, List<String> servers) {
        String key = "'HKLM:\\" + REGISTRY.formatted(service) + id + "'";
        return "  if (Test-Path -LiteralPath " + key + ") { Set-ItemProperty -LiteralPath " + key
                + " -Name NameServer -Value '" + String.join(",", servers) + "' }\n";
    }

    @Override
    public void flushCache() throws IOException {
        requireSuccess(runner.run(List.of(system32 + "ipconfig.exe", "/flushdns")));
    }

    private String powerShell(String script) throws IOException {
        // Pełna ścieżka, żeby administrator nie uruchomił podstawionego pliku o tej samej nazwie.
        // Kodowanie Base64 omija zasady cudzysłowów wiersza poleceń.
        byte[] encoded = WRAPPER.formatted(script).getBytes(StandardCharsets.UTF_16LE);
        return requireSuccess(runner.run(List.of(
                system32 + "WindowsPowerShell\\v1.0\\powershell.exe", "-NoProfile", "-NonInteractive",
                "-EncodedCommand", Base64.getEncoder().encodeToString(encoded))));
    }

    private static String requireSuccess(Result result) throws IOException {
        if (result.exitCode() != 0) {
            String reason = result.error().isBlank() ? "kod " + result.exitCode() : result.error().strip();
            throw new IOException("Windows odrzucił polecenie: " + reason);
        }
        return result.output();
    }

    private static void requireGuid(String id) throws IOException {
        if (!GUID.matcher(id).matches()) {
            throw new IOException("Nieprawidłowy identyfikator karty: " + id);
        }
    }

    private static List<String> servers(String text) {
        String trimmed = text.strip();
        return trimmed.isEmpty() ? List.of() : List.of(trimmed.split("[, ]+"));
    }
}
