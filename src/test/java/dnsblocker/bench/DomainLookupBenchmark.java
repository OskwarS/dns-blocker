package dnsblocker.bench;

import dnsblocker.blocklist.DomainSet;
import dnsblocker.blocklist.HashDomainSet;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/** Czas jednego sprawdzenia nazwy w HashSet i w drzewie. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(value = 2, jvmArgsAppend = "-Xmx2g")
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
public class DomainLookupBenchmark {
    private static final int NAMES = 1 << 16;

    @Param({"100000", "500000", "1000000"})
    int size;

    @Param({"hash", "trie"})
    String structure;

    @Param({"hit", "miss"})
    String kind;

    private DomainSet domains;
    private byte[][] names;
    private int next;

    @Setup
    public void prepare() {
        Set<String> blocklist = SampleDomains.blocklist(size, 1);
        domains = structure.equals("hash") ? new HashDomainSet(blocklist) : new TrieDomainSet(blocklist);
        List<String> sample = kind.equals("hit")
                ? SampleDomains.hits(blocklist, NAMES, 2)
                : SampleDomains.misses(NAMES, 3);
        names = sample.stream().map(name -> name.getBytes(StandardCharsets.ISO_8859_1)).toArray(byte[][]::new);
    }

    /**
     * Za każdym razem nowy String, tak jak w serwerze. Java zapamiętuje hash wewnątrz obiektu,
     * więc powtarzanie tych samych obiektów dawałoby HashSet darmowe liczenie hasha.
     */
    private String nextName() {
        return new String(names[next++ & (NAMES - 1)], StandardCharsets.ISO_8859_1);
    }

    @Benchmark
    public boolean lookup() {
        return domains.containsDomainOrParent(nextName());
    }
}
