package dnsblocker.bench;

import dnsblocker.cache.DnsCache;
import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.testing.FakeUpstream;
import java.time.InstantSource;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

/** Czy jedna blokada w cache przeszkadza, gdy czyta naraz wiele wątków. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(2)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
public class CacheBenchmark {
    private static final int ENTRIES = 10_000;

    private DnsCache cache;
    private byte[][] packets;
    private DnsQuery[] queries;

    @Setup
    public void fill() throws Exception {
        cache = new DnsCache(ENTRIES, InstantSource.system());
        packets = new byte[ENTRIES][];
        queries = new DnsQuery[ENTRIES];
        for (int i = 0; i < ENTRIES; i++) {
            packets[i] = LoadBenchmark.query("host" + i + ".example.com");
            queries[i] = DnsParser.parseQuery(packets[i]);
            cache.put(queries[i], FakeUpstream.answer(packets[i]));
        }
    }

    private Optional<byte[]> read() {
        int i = ThreadLocalRandom.current().nextInt(ENTRIES);
        Optional<byte[]> response = cache.get(packets[i], queries[i]);
        if (response.isEmpty()) {
            throw new IllegalStateException("Pomiar ma dotyczyć tylko trafień");
        }
        return response;
    }

    @Benchmark
    @Threads(1)
    public Optional<byte[]> threads01() {
        return read();
    }

    @Benchmark
    @Threads(4)
    public Optional<byte[]> threads04() {
        return read();
    }

    @Benchmark
    @Threads(16)
    public Optional<byte[]> threads16() {
        return read();
    }
}
