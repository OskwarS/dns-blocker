package dnsblocker.bench;

import dnsblocker.blocklist.DomainSet;
import dnsblocker.blocklist.HashDomainSet;
import java.util.function.Function;
import java.util.Set;

/** Ile pamięci zostaje zajęte przez samą strukturę razem z jej napisami. */
final class MemoryBenchmark {
    private MemoryBenchmark() {
    }

    public static void main(String[] args) throws InterruptedException {
        measure("rozgrzewka", 1_000, HashDomainSet::new);
        measure("rozgrzewka", 1_000, TrieDomainSet::new);
        for (int size : new int[] {100_000, 500_000, 1_000_000}) {
            measure("HashSet", size, HashDomainSet::new);
            measure("trie", size, TrieDomainSet::new);
        }
    }

    private static void measure(String name, int size, Function<Set<String>, DomainSet> factory)
            throws InterruptedException {
        long before = usedMemory();
        DomainSet domains = factory.apply(SampleDomains.blocklist(size, 1)); // zbiór wejściowy od razu znika
        long used = usedMemory() - before;
        System.out.printf("%-10s %,10d domen: %6.1f MB, %4d B na domenę%n",
                name, domains.size(), used / 1e6, used / domains.size());
    }

    private static long usedMemory() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }
}
