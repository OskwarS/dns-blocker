package dnsblocker.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.blocklist.HashDomainSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Szybkość porównujemy dopiero wtedy, gdy obie struktury dają te same odpowiedzi. */
class TrieDomainSetTest {

    @Test
    void handlesParentsSubdomainsAndEscapedDots() {
        TrieDomainSet trie = new TrieDomainSet(Set.of("ads.example.com", "example.org"));

        assertTrue(trie.containsDomainOrParent("ads.example.com"));
        assertTrue(trie.containsDomainOrParent("a.b.example.org"));
        assertFalse(trie.containsDomainOrParent("example.com"));
        assertFalse(trie.containsDomainOrParent("com"));
        assertFalse(trie.containsDomainOrParent("badexample.org"));
        assertFalse(trie.containsDomainOrParent("bad\\.example.org"));
        assertFalse(trie.containsDomainOrParent(""));
        assertEquals(2, trie.size());
    }

    @Test
    void agreesWithHashSet() {
        // Krótkie etykiety z małego alfabetu, żeby często trafiać na wspólne końcówki.
        Random random = new Random(7);
        Set<String> blocked = randomNames(random, 6_000).stream()
                .filter(name -> name.split("\\.").length >= 3) // sama końcówka blokowałaby prawie wszystko
                .collect(Collectors.toSet());
        List<String> names = randomNames(random, 10_000);
        HashDomainSet hash = new HashDomainSet(blocked);
        TrieDomainSet trie = new TrieDomainSet(blocked);

        int hits = 0;
        for (String name : names) {
            assertEquals(hash.containsDomainOrParent(name), trie.containsDomainOrParent(name), name);
            hits += hash.containsDomainOrParent(name) ? 1 : 0;
        }
        assertEquals(hash.size(), trie.size());
        assertTrue(hits > 1_000 && hits < 9_000, "trafień: " + hits); // test musi obejmować oba wyniki
    }

    @Test
    void sampleDomainsAreHitsAndMissesAsNamed() {
        Set<String> blocked = SampleDomains.blocklist(5_000, 1);
        HashDomainSet set = new HashDomainSet(blocked);

        assertEquals(5_000, blocked.size());
        assertTrue(SampleDomains.hits(blocked, 1_000, 2).stream().allMatch(set::containsDomainOrParent));
        assertTrue(SampleDomains.misses(1_000, 3).stream().noneMatch(set::containsDomainOrParent));
    }

    @Test
    void computesPercentiles() {
        long[] times = new long[100];
        for (int i = 0; i < 100; i++) {
            times[i] = 100 - i;
        }
        assertEquals(50, LoadBenchmark.percentile(times, 50));
        assertEquals(99, LoadBenchmark.percentile(times, 99));
        assertEquals(7, LoadBenchmark.percentile(new long[] {7}, 99));
    }

    private static List<String> randomNames(Random random, int count) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            StringBuilder name = new StringBuilder();
            int labels = 1 + random.nextInt(5);
            for (int label = 0; label < labels; label++) {
                name.append(label == 0 ? "" : ".").append((char) ('a' + random.nextInt(8)))
                        .append(random.nextInt(4) == 0 ? "x" : "");
            }
            names.add(name.toString());
        }
        return names;
    }
}
