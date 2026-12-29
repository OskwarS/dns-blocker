package dnsblocker.bench;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.blocklist.HashDomainSet;
import dnsblocker.cache.DnsCache;
import dnsblocker.panel.BypassCheck;
import dnsblocker.server.DnsServer;
import dnsblocker.server.QueryHandler;
import dnsblocker.stats.Outcome;
import dnsblocker.stats.Stats;
import dnsblocker.testing.FakeUpstream;
import dnsblocker.upstream.NetworkUpstream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Obciąża prawdziwy serwer przez UDP. Każdy klient czeka na odpowiedź, zanim zada następne pytanie.
 * Klienci, serwer i fałszywy internet dzielą jeden komputer, więc wyniki zaniżają możliwości serwera.
 */
final class LoadBenchmark {
    private static final int REPEATS = 5;
    private static final Duration WARM_UP = Duration.ofSeconds(2);
    private static final Duration RUN = Duration.ofSeconds(1);
    private static final int MAX_CONCURRENT = 1000;
    private static final AtomicLong UNIQUE = new AtomicLong();

    private record Result(double perSecond, long medianNanos, long p99Nanos, int lost) {
    }

    /** Nazwa pytania i wynik, którego oczekujemy, żeby na pewno mierzyć to, co trzeba. */
    private enum Scenario {
        BLOCKED("blokada", Outcome.BLOCKED), CACHED("cache", Outcome.CACHE), FORWARDED("przekazanie", Outcome.FORWARDED);

        private final String label;
        private final Outcome expected;

        Scenario(String label, Outcome expected) {
            this.label = label;
            this.expected = expected;
        }

        private String nextName() {
            return switch (this) {
                case BLOCKED -> "ads.blocked.example";
                case CACHED -> "cached.example.com";
                case FORWARDED -> "u" + UNIQUE.incrementAndGet() + ".example.com";
            };
        }
    }

    private static final class Setup implements AutoCloseable {
        private final FakeUpstream internet;
        private final Stats stats = new Stats(InstantSource.system());
        private final DnsServer server;

        Setup(Duration upstreamDelay, ExecutorService workers) throws IOException {
            internet = new FakeUpstream(upstreamDelay);
            Blocklist blocklist = new Blocklist(
                    new HashDomainSet(Set.of("blocked.example")), new HashDomainSet(Set.of()));
            server = new DnsServer(new QueryHandler(blocklist, new DnsCache(10_000, InstantSource.system()),
                    new NetworkUpstream(List.of(internet.address()), Duration.ofSeconds(2)), stats, new BypassCheck()),
                    List.of(new InetSocketAddress("127.0.0.1", 0)), MAX_CONCURRENT, workers);
            server.start();
        }

        @Override
        public void close() {
            server.close();
            internet.close();
        }
    }

    private LoadBenchmark() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== Czas odpowiedzi: 1 klient, serwer nadrzędny odpowiada od razu");
        try (Setup setup = new Setup(Duration.ZERO, Executors.newVirtualThreadPerTaskExecutor())) {
            compare(setup, 1);
            System.out.println("== Przepustowość: 32 klientów naraz");
            compare(setup, 32);
        }

        System.out.println("== Wątki przy opóźnieniu 50 ms: 200 klientów naraz, same przekazania");
        List<String> labels = List.of("pula 50 wątków", "pula 200 wątków", "wątki wirtualne");
        List<Supplier<ExecutorService>> executors = List.of(() -> Executors.newFixedThreadPool(50),
                () -> Executors.newFixedThreadPool(200), Executors::newVirtualThreadPerTaskExecutor);
        List<Setup> setups = new ArrayList<>();
        List<List<Result>> results = new ArrayList<>();
        try {
            for (Supplier<ExecutorService> executor : executors) {
                Setup setup = new Setup(Duration.ofMillis(50), executor.get());
                setups.add(setup);
                results.add(new ArrayList<>());
                run(setup, Scenario.FORWARDED, 200, WARM_UP);
            }
            // Na zmianę, żeby chwilowe obciążenie komputera nie trafiło tylko w jeden wariant.
            for (int i = 0; i < REPEATS; i++) {
                for (int variant = 0; variant < setups.size(); variant++) {
                    results.get(variant).add(run(setups.get(variant), Scenario.FORWARDED, 200, RUN));
                }
            }
        } finally {
            setups.forEach(Setup::close);
        }
        for (int variant = 0; variant < labels.size(); variant++) {
            print(labels.get(variant), results.get(variant));
        }
    }

    private static void compare(Setup setup, int clients) throws Exception {
        List<List<Result>> results = new ArrayList<>();
        for (Scenario scenario : Scenario.values()) {
            results.add(new ArrayList<>());
            run(setup, scenario, clients, WARM_UP);
        }
        for (int i = 0; i < REPEATS; i++) {
            for (Scenario scenario : Scenario.values()) {
                results.get(scenario.ordinal()).add(run(setup, scenario, clients, RUN));
            }
        }
        for (Scenario scenario : Scenario.values()) {
            print(scenario.label, results.get(scenario.ordinal()));
        }
    }

    private static Result run(Setup setup, Scenario scenario, int clients, Duration duration) throws Exception {
        long before = setup.stats.snapshot().counts().get(scenario.expected);
        AtomicInteger lost = new AtomicInteger();
        List<long[]> perClient = new ArrayList<>();
        long start = System.nanoTime();
        long end = start + duration.toNanos();
        try (ExecutorService executor = Executors.newFixedThreadPool(clients)) {
            Callable<long[]> client = () -> askUntil(end, setup.server.boundAddresses().getFirst(), scenario, lost);
            List<Future<long[]>> futures = new ArrayList<>();
            for (int i = 0; i < clients; i++) {
                futures.add(executor.submit(client));
            }
            for (Future<long[]> future : futures) {
                perClient.add(future.get());
            }
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        long[] times = perClient.stream().flatMapToLong(Arrays::stream).toArray();

        long counted = setup.stats.snapshot().counts().get(scenario.expected) - before;
        // Pierwsze pytanie o nazwę z cache jest jeszcze przekazaniem.
        if (counted < times.length - clients) {
            throw new IllegalStateException(scenario + ": tylko " + counted + " z " + times.length + " miało ten wynik");
        }
        return new Result(times.length / seconds, percentile(times, 50), percentile(times, 99), lost.get());
    }

    private static long[] askUntil(long end, InetSocketAddress server, Scenario scenario, AtomicInteger lost)
            throws IOException {
        long[] times = new long[1024];
        int count = 0;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(server);
            socket.setSoTimeout(5000);
            DatagramPacket answer = new DatagramPacket(new byte[512], 512);
            while (System.nanoTime() < end) {
                byte[] packet = query(scenario.nextName());
                long start = System.nanoTime();
                socket.send(new DatagramPacket(packet, packet.length));
                try {
                    socket.receive(answer);
                } catch (SocketTimeoutException e) {
                    lost.incrementAndGet();
                    continue;
                }
                if (count == times.length) {
                    times = Arrays.copyOf(times, count * 2);
                }
                times[count++] = System.nanoTime() - start;
            }
        }
        return Arrays.copyOf(times, count);
    }

    /** Mediany z pięciu powtórzeń oraz najniższa i najwyższa przepustowość. */
    private static void print(String label, List<Result> results) {
        System.out.printf("%-16s %,8.0f zapytań/s (%,.0f–%,.0f)  mediana %7.3f ms  p99 %7.3f ms  zgubione %d%n", label,
                results.stream().mapToDouble(Result::perSecond).sorted().toArray()[REPEATS / 2],
                results.stream().mapToDouble(Result::perSecond).min().orElseThrow(),
                results.stream().mapToDouble(Result::perSecond).max().orElseThrow(),
                percentile(results.stream().mapToLong(Result::medianNanos).toArray(), 50) / 1e6,
                percentile(results.stream().mapToLong(Result::p99Nanos).toArray(), 50) / 1e6,
                results.stream().mapToInt(Result::lost).sum());
    }

    static long percentile(long[] times, int percent) {
        long[] sorted = times.clone();
        Arrays.sort(sorted);
        return sorted[Math.max(0, (int) Math.ceil(sorted.length * percent / 100.0) - 1)];
    }

    /** Zwykłe pytanie o adres IPv4. */
    static byte[] query(String name) {
        ByteBuffer packet = ByteBuffer.allocate(12 + name.length() + 2 + 4);
        packet.putShort((short) 1).putShort((short) 0x0100).putShort((short) 1).position(12);
        for (String label : name.split("\\.")) {
            packet.put((byte) label.length()).put(label.getBytes(StandardCharsets.US_ASCII));
        }
        return packet.put((byte) 0).putShort((short) 1).putShort((short) 1).array();
    }
}
