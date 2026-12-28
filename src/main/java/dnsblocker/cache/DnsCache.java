package dnsblocker.cache;

import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.protocol.DnsResponse;
import dnsblocker.protocol.MalformedPacketException;
import dnsblocker.protocol.Question;
import dnsblocker.protocol.RecordInfo;
import dnsblocker.protocol.RecordInfo.Section;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Pamięta gotowe odpowiedzi do końca ich ważności. Po przekroczeniu limitu usuwa
 * wpis najdawniej używany (LRU).
 */
public final class DnsCache {
    private static final int HEADER_LENGTH = 12;
    private static final int TYPE_SOA = 6;
    private static final int TYPE_OPT = 41;
    private static final int RCODE_OK = 0;
    private static final int RCODE_NXDOMAIN = 3;
    /** Dwie nazwy (co najmniej po bajcie) i pięć liczb po 4 bajty. */
    private static final int MIN_SOA_LENGTH = 22;

    private final InstantSource clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Key, CachedAnswer> entries;

    /** Wszystko, od czego zależy treść odpowiedzi. */
    private record Key(Question question, boolean hasEdns, boolean dnssecOk, boolean checkingDisabled) {
        static Key of(DnsQuery query) {
            return new Key(query.question(), query.hasEdns(), query.dnssecOk(), query.checkingDisabled());
        }
    }

    private record CachedAnswer(byte[] response, List<RecordInfo> timedRecords, Instant storedAt, long lifetimeSeconds) {
    }

    public DnsCache(int maxEntries, InstantSource clock) {
        this.clock = clock;
        // accessOrder = true: każdy odczyt przesuwa wpis na koniec, więc na początku jest najdawniej używany.
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, CachedAnswer> eldest) {
                return size() > maxEntries;
            }
        };
    }

    /** Odpowiedź dopasowana do nowego zapytania, z TTL pomniejszonym o czas w cache. */
    public Optional<byte[]> get(byte[] query, DnsQuery parsed) {
        Key key = Key.of(parsed);
        CachedAnswer cached;
        long age;
        lock.lock();
        try {
            cached = entries.get(key);
            if (cached == null) {
                return Optional.empty();
            }
            Duration elapsed = Duration.between(cached.storedAt(), clock.instant());
            age = elapsed.toSeconds();
            // Ujemny czas oznacza cofnięty zegar: nie wiemy, ile naprawdę minęło.
            if (elapsed.isNegative() || age >= cached.lifetimeSeconds()) {
                entries.remove(key);
                return Optional.empty();
            }
        } finally {
            lock.unlock();
        }
        // Wpis się nie zmienia, więc kopiowanie nie musi blokować innych wątków.
        return Optional.of(adapt(cached, age, query, parsed));
    }

    public void put(DnsQuery parsed, byte[] response) {
        DnsResponse answer;
        try {
            answer = DnsParser.parseResponse(response);
        } catch (MalformedPacketException e) {
            return;
        }
        List<RecordInfo> timed = answer.records().stream().filter(record -> record.type() != TYPE_OPT).toList();
        long lifetime = lifetimeSeconds(answer, timed, response);
        if (lifetime <= 0) {
            return;
        }
        CachedAnswer cached = new CachedAnswer(response.clone(), timed, clock.instant(), lifetime);
        lock.lock();
        try {
            entries.put(Key.of(parsed), cached);
        } finally {
            lock.unlock();
        }
    }

    /** Zero oznacza, że odpowiedzi nie wolno zapisać. */
    private static long lifetimeSeconds(DnsResponse answer, List<RecordInfo> timed, byte[] response) {
        if (answer.truncated() || answer.rcode() != RCODE_OK && answer.rcode() != RCODE_NXDOMAIN) {
            return 0;
        }
        long shortest = timed.stream().mapToLong(RecordInfo::ttl).min().orElse(0);
        boolean negative = answer.rcode() == RCODE_NXDOMAIN
                || timed.stream().noneMatch(record -> record.section() == Section.ANSWER);
        if (!negative) {
            return shortest;
        }
        // RFC 2308: jak długo pamiętać brak odpowiedzi, mówi ostatnie pole rekordu SOA (MINIMUM).
        return timed.stream()
                .filter(record -> record.section() == Section.AUTHORITY && record.type() == TYPE_SOA
                        && record.rdataLength() >= MIN_SOA_LENGTH)
                .mapToLong(soa -> readUint32(response, soa.rdataOffset() + soa.rdataLength() - 4))
                .map(minimum -> Math.min(minimum, shortest))
                .findFirst()
                .orElse(0);
    }

    private static byte[] adapt(CachedAnswer cached, long age, byte[] query, DnsQuery parsed) {
        byte[] response = cached.response().clone();
        response[0] = query[0];
        response[1] = query[1];
        response[2] = (byte) (response[2] & ~1 | query[2] & 1); // flaga RD
        // Nazwy różnią się najwyżej wielkością liter, więc pytanie ma tę samą długość.
        System.arraycopy(query, HEADER_LENGTH, response, HEADER_LENGTH, parsed.questionEnd() - HEADER_LENGTH);
        ByteBuffer buffer = ByteBuffer.wrap(response);
        for (RecordInfo record : cached.timedRecords()) {
            buffer.putInt(record.ttlOffset(), (int) (record.ttl() - age));
        }
        return response;
    }

    private static long readUint32(byte[] packet, int offset) {
        return ByteBuffer.wrap(packet).getInt(offset) & 0xFFFF_FFFFL;
    }
}
