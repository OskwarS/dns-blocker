package dnsblocker.blocklist;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Czyta listę w formacie pliku hosts ({@code 0.0.0.0 domena}) albo z jedną domeną w linii.
 * Linie, których nie rozumie, pomija.
 */
public final class BlocklistParser {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern ADDRESS = Pattern.compile("[0-9.]+|[0-9a-f]*:[0-9a-f:.]*(%\\w+)?");
    /** Co najmniej dwie etykiety, a ostatnia zawiera literę, więc adres IPv4 nie pasuje. */
    private static final Pattern DOMAIN =
            Pattern.compile("(?:[a-z0-9_-]{1,63}\\.)+(?=[0-9_-]*[a-z])[a-z0-9_-]{1,63}");
    private static final int MAX_DOMAIN_LENGTH = 253;

    private BlocklistParser() {
    }

    public static Set<String> parse(BufferedReader reader) throws IOException {
        Set<String> domains = new HashSet<>();
        String line;
        while ((line = reader.readLine()) != null) {
            String[] words = WHITESPACE.split(clean(line));
            if (words.length == 1) {
                addDomain(domains, words[0]);
            } else if (ADDRESS.matcher(words[0]).matches()) {
                for (int i = 1; i < words.length; i++) {
                    addDomain(domains, words[i]);
                }
            }
        }
        return domains;
    }

    private static String clean(String line) {
        int comment = line.indexOf('#');
        String content = comment == -1 ? line : line.substring(0, comment);
        // Niektóre edytory w Windows zaczynają plik niewidocznym znakiem BOM.
        return content.replace("\uFEFF", "").strip().toLowerCase(Locale.ROOT);
    }

    private static void addDomain(Set<String> domains, String word) {
        String domain = word.endsWith(".") ? word.substring(0, word.length() - 1) : word;
        if (domain.length() <= MAX_DOMAIN_LENGTH && DOMAIN.matcher(domain).matches()) {
            domains.add(domain);
        }
    }
}
