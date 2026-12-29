package dnsblocker.windows;

import java.net.InetAddress;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Ustawienia DNS jednej karty sieciowej.
 *
 * @param id          stały identyfikator (GUID); nazwę użytkownik może zmienić
 * @param manualV4    serwery IPv4 wpisane ręcznie; pusta lista oznacza tryb automatyczny
 * @param manualV6    to samo dla IPv6
 * @param effectiveV4 serwery IPv4, których Windows teraz używa
 * @param effectiveV6 to samo dla IPv6
 */
public record AdapterDns(
        String id,
        String name,
        List<String> manualV4,
        List<String> manualV6,
        List<String> effectiveV4,
        List<String> effectiveV6) {

    /** Windows wpisuje je sam, gdy karta nie dostała żadnego serwera IPv6. Nikt pod nimi nie odpowiada. */
    private static final Set<String> WINDOWS_PLACEHOLDERS =
            Set.of("fec0:0:0:ffff::1", "fec0:0:0:ffff::2", "fec0:0:0:ffff::3");

    public AdapterDns {
        manualV4 = List.copyOf(manualV4);
        manualV6 = List.copyOf(manualV6);
        effectiveV4 = List.copyOf(effectiveV4);
        effectiveV6 = List.copyOf(effectiveV6);
    }

    /** Fałsz dla kart, które mają tylko puste adresy domyślne Windows. */
    public boolean hasRealServer() {
        return !realServers().isEmpty();
    }

    /** Używane serwery bez pustych adresów domyślnych, najpierw IPv4. */
    public List<String> realServers() {
        return Stream.concat(effectiveV4.stream(), effectiveV6.stream())
                .filter(server -> !WINDOWS_PLACEHOLDERS.contains(server))
                .toList();
    }

    /** Czy choć jeden ręcznie wpisany serwer to ten komputer. */
    public boolean pointsToLoopback() {
        return Stream.concat(manualV4.stream(), manualV6.stream())
                .anyMatch(AdapterDns::isLoopback);
    }

    static boolean isLoopback(String server) {
        return server.startsWith("127.") || server.equals("::1");
    }

    /** Porównuje adresy, a nie ich zapis, bo Windows może np. skrócić adres IPv6. */
    public boolean hasSameManualServers(AdapterDns other) {
        return addresses(manualV4).equals(addresses(other.manualV4))
                && addresses(manualV6).equals(addresses(other.manualV6));
    }

    private static List<InetAddress> addresses(List<String> servers) {
        return servers.stream().map(InetAddress::ofLiteral).toList();
    }
}
