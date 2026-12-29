package dnsblocker.bench;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Powtarzalne, sztuczne domeny o budowie podobnej do prawdziwej listy. */
final class SampleDomains {
    private static final String[] SUFFIXES = {"com", "com", "com", "net", "org", "pl", "de", "info", "co.uk", "io"};
    private static final String[] SUBDOMAINS = {"ads", "www", "track", "cdn", "pixel", "stats"};
    private static final int REGISTERED_PER_SUBDOMAIN = 3;

    private SampleDomains() {
    }

    static Set<String> blocklist(int size, long seed) {
        Random random = new Random(seed);
        Set<String> domains = new HashSet<>();
        List<String> registered = new ArrayList<>();
        while (domains.size() < size) {
            // Część wpisów to kilka subdomen tej samej domeny, jak ads.x.com i track.x.com.
            if (!registered.isEmpty() && random.nextInt(REGISTERED_PER_SUBDOMAIN) == 0) {
                domains.add(subdomain(random) + "." + registered.get(random.nextInt(registered.size())));
            } else {
                String domain = randomDomain(random);
                registered.add(domain);
                domains.add(domain);
            }
        }
        return domains;
    }

    /** Połowa to nazwy z listy, a połowa ich subdomeny. */
    static List<String> hits(Set<String> blocklist, int count, long seed) {
        List<String> all = new ArrayList<>(blocklist);
        Random random = new Random(seed);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String domain = all.get(random.nextInt(all.size()));
            names.add(i % 2 == 0 ? domain : subdomain(random) + "." + domain);
        }
        return names;
    }

    /** Nazwy spoza listy o tych samych końcówkach, od dwóch do czterech etykiet. */
    static List<String> misses(int count, long seed) {
        Random random = new Random(seed);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String domain = "x-" + randomDomain(random); // na liście nie ma myślników
            names.add(i % 2 == 0 ? domain : subdomain(random) + "." + domain);
        }
        return names;
    }

    private static String subdomain(Random random) {
        return SUBDOMAINS[random.nextInt(SUBDOMAINS.length)] + random.nextInt(100);
    }

    private static String randomDomain(Random random) {
        StringBuilder name = new StringBuilder();
        int length = 6 + random.nextInt(12);
        for (int i = 0; i < length; i++) {
            name.append((char) ('a' + random.nextInt(26)));
        }
        return name.append('.').append(SUFFIXES[random.nextInt(SUFFIXES.length)]).toString();
    }
}
