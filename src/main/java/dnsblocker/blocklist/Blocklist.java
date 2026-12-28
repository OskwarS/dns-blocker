package dnsblocker.blocklist;

/** Decyduje, czy domena jest blokowana. Wyjątki mają pierwszeństwo przed listą. */
public record Blocklist(DomainSet blocked, DomainSet allowed) {
    public boolean isBlocked(String name) {
        return blocked.containsDomainOrParent(name) && !allowed.containsDomainOrParent(name);
    }
}
