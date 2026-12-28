package dnsblocker.blocklist;

import java.util.HashSet;
import java.util.Set;

/**
 * Sprawdza nazwę i kolejne domeny nadrzędne w {@link HashSet}. Liczba kroków zależy od liczby
 * etykiet w nazwie, a nie od rozmiaru listy.
 *
 * <p>Po utworzeniu nic się nie zmienia, więc wiele wątków może czytać bez blokad.
 */
public final class HashDomainSet implements DomainSet {
    private final Set<String> domains;

    public HashDomainSet(Set<String> domains) {
        this.domains = new HashSet<>(domains);
    }

    @Override
    public boolean containsDomainOrParent(String name) {
        for (String domain = name; !domain.isEmpty(); domain = DomainSet.parentOf(domain)) {
            if (domains.contains(domain)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public int size() {
        return domains.size();
    }
}
