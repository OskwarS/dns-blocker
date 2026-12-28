package dnsblocker.cache;

import static dnsblocker.testing.Packets.A_IN;
import static dnsblocker.testing.Packets.EXAMPLE_COM;
import static dnsblocker.testing.Packets.bytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.MalformedPacketException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DnsCacheTest {
    private static final byte[] QUERY = bytes("1234 0100 0001 0000 0000 0000", EXAMPLE_COM, A_IN);
    private static final String ONE_ANSWER = "1234 8180 0001 0001 0000 0000";

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final DnsCache cache = new DnsCache(100, () -> now);

    @Test
    void lowersTtlByTimeSpentInCache() throws Exception {
        put(QUERY, answer("0000012c")); // 300 s

        pass(100);
        assertArrayEquals(answer("000000c8"), get(QUERY).orElseThrow()); // 200 s
        pass(199);
        assertArrayEquals(answer("00000001"), get(QUERY).orElseThrow());
        pass(1);
        assertTrue(get(QUERY).isEmpty());
    }

    @Test
    void expiresWithShortestTtl() throws Exception {
        put(QUERY, bytes("1234 8180 0001 0002 0000 0000", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 0000012c 0004 01020304",
                "c00c 0001 0001 0000003c 0004 05060708"));

        pass(59);
        assertArrayEquals(bytes("1234 8180 0001 0002 0000 0000", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 000000f1 0004 01020304",
                "c00c 0001 0001 00000001 0004 05060708"), get(QUERY).orElseThrow());
        pass(1);
        assertTrue(get(QUERY).isEmpty());
    }

    @Test
    void answersWithIdNameCaseAndRecursionFlagOfNewQuery() throws Exception {
        String mixedCase = "07 4578416d506c45 03 436f4d 00";
        put(QUERY, answer("0000012c"));

        assertArrayEquals(
                bytes("beef 8080 0001 0001 0000 0000", mixedCase, A_IN, "c00c 0001 0001 0000012c 0004 01020304"),
                get(bytes("beef 0000 0001 0000 0000 0000", mixedCase, A_IN)).orElseThrow());
    }

    @Test
    void leavesOptRecordUntouched() throws Exception {
        byte[] query = bytes("1234 0100 0001 0000 0000 0001", EXAMPLE_COM, A_IN, "00 0029 04d0 00000000 0000");
        // Pole TTL w OPT to flagi: tutaj zero, które nie może oznaczać "już nieważne".
        String header = "1234 8180 0001 0001 0000 0001";
        String opt = "00 0029 04d0 00000000 0000";
        put(query, bytes(header, EXAMPLE_COM, A_IN, "c00c 0001 0001 0000012c 0004 01020304", opt));

        pass(100);
        assertArrayEquals(bytes(header, EXAMPLE_COM, A_IN, "c00c 0001 0001 000000c8 0004 01020304", opt),
                get(query).orElseThrow());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "inny typ,      1234 0100 0001 0000 0000 0000, 001c 0001, ''",
            "inna klasa,    1234 0100 0001 0000 0000 0000, 0001 0003, ''",
            "flaga CD,      1234 0110 0001 0000 0000 0000, 0001 0001, ''",
            "z EDNS,        1234 0100 0001 0000 0000 0001, 0001 0001, 00 0029 04d0 00000000 0000",
            "z EDNS i DO,   1234 0100 0001 0000 0000 0001, 0001 0001, 00 0029 04d0 00008000 0000"
    })
    void keepsDifferentQuestionsApart(String description, String header, String typeAndClass, String opt)
            throws Exception {
        put(QUERY, answer("0000012c"));

        assertTrue(get(bytes(header, EXAMPLE_COM, typeAndClass, opt)).isEmpty());
    }

    @Test
    void separatesDnssecQueriesFromPlainEdnsQueries() throws Exception {
        String header = "1234 0100 0001 0000 0000 0001";
        put(bytes(header, EXAMPLE_COM, A_IN, "00 0029 04d0 00000000 0000"), answer("0000012c"));

        assertTrue(get(bytes(header, EXAMPLE_COM, A_IN, "00 0029 04d0 00008000 0000")).isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            // TTL rekordu SOA, pole MINIMUM, oczekiwana ważność w sekundach
            "NXDOMAIN: krótsze MINIMUM,       8183, 00000384, 0000012c, 300",
            "NXDOMAIN: krótszy TTL,           8183, 0000003c, 0000012c, 60",
            "pusta odpowiedź: krótsze MINIMUM, 8180, 00000384, 0000012c, 300"
    })
    void keepsNegativeAnswerAccordingToSoa(String description, String flags, String ttl, String minimum, int seconds)
            throws Exception {
        put(QUERY, bytes("1234", flags, "0001 0000 0001 0000", EXAMPLE_COM, A_IN,
                "c014 0006 0001", ttl, "0016 00 00 00000001 00000002 00000003 00000004", minimum));

        pass(seconds - 1);
        assertTrue(get(QUERY).isPresent());
        pass(1);
        assertTrue(get(QUERY).isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "NXDOMAIN bez SOA,        1234 8183 0001 0000 0000 0000, ''",
            "pusta bez SOA,           1234 8180 0001 0000 0000 0000, ''",
            "za krótkie dane SOA,     1234 8183 0001 0000 0001 0000, c014 0006 0001 0000012c 0002 0000",
            "SERVFAIL,                1234 8182 0001 0001 0000 0000, c00c 0001 0001 0000012c 0004 01020304",
            "ucięta (TC),             1234 8380 0001 0001 0000 0000, c00c 0001 0001 0000012c 0004 01020304",
            "TTL 0,                   1234 8180 0001 0001 0000 0000, c00c 0001 0001 00000000 0004 01020304",
            "uszkodzona,              1234 8180 0001 0002 0000 0000, c00c 0001 0001 0000012c 0004 01020304"
    })
    void doesNotStore(String description, String header, String records) throws Exception {
        put(QUERY, bytes(header, EXAMPLE_COM, A_IN, records));

        assertTrue(get(QUERY).isEmpty());
    }

    @Test
    void removesLeastRecentlyUsedEntryAboveLimit() throws Exception {
        DnsCache small = new DnsCache(2, () -> now);
        byte[][] queries = {query("61"), query("62"), query("63")};
        small.put(DnsParser.parseQuery(queries[0]), answerTo("61"));
        small.put(DnsParser.parseQuery(queries[1]), answerTo("62"));
        small.get(queries[0], DnsParser.parseQuery(queries[0])); // "a" użyte później niż "b"
        small.put(DnsParser.parseQuery(queries[2]), answerTo("63"));

        assertTrue(small.get(queries[0], DnsParser.parseQuery(queries[0])).isPresent());
        assertTrue(small.get(queries[1], DnsParser.parseQuery(queries[1])).isEmpty());
        assertTrue(small.get(queries[2], DnsParser.parseQuery(queries[2])).isPresent());
    }

    @Test
    void isNotAffectedByChangesToArraysOutside() throws Exception {
        byte[] response = answer("0000012c");
        put(QUERY, response);
        response[response.length - 1] = 99;
        byte[] returned = get(QUERY).orElseThrow();
        returned[returned.length - 1] = 99;

        assertArrayEquals(answer("0000012c"), get(QUERY).orElseThrow());
    }

    @Test
    void dropsEntryWhenClockGoesBack() throws Exception {
        put(QUERY, answer("0000012c"));

        pass(-10); // zmiana zegara systemowego nie może wydłużyć TTL
        assertEquals(Optional.empty(), get(QUERY));
    }

    private void pass(int seconds) {
        now = now.plusSeconds(seconds);
    }

    private void put(byte[] query, byte[] response) throws MalformedPacketException {
        cache.put(DnsParser.parseQuery(query), response);
    }

    private Optional<byte[]> get(byte[] query) throws MalformedPacketException {
        return cache.get(query, DnsParser.parseQuery(query));
    }

    private static byte[] answer(String ttl) {
        return bytes(ONE_ANSWER, EXAMPLE_COM, A_IN, "c00c 0001 0001", ttl, "0004 01020304");
    }

    private static byte[] query(String letter) {
        return bytes("1234 0100 0001 0000 0000 0000", "01", letter, EXAMPLE_COM, A_IN);
    }

    private static byte[] answerTo(String letter) {
        return bytes(ONE_ANSWER, "01", letter, EXAMPLE_COM, A_IN, "c00c 0001 0001 0000012c 0004 01020304");
    }
}
