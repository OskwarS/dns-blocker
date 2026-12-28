package dnsblocker.blocklist;

/** Zbiór domen, w którym domena obejmuje też wszystkie swoje subdomeny. */
public interface DomainSet {
    /** Nazwa w postaci z {@code Question}: małe litery, bez końcowej kropki. */
    boolean containsDomainOrParent(String name);

    int size();

    /** Domena o poziom wyżej, np. {@code example.com} dla {@code ads.example.com}, albo pusty napis. */
    static String parentOf(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\\') {
                i++; // znak po ukośniku należy do etykiety, nawet jeśli to kropka
            } else if (c == '.') {
                return name.substring(i + 1);
            }
        }
        return "";
    }
}
