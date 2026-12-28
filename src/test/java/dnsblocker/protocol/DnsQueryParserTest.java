package dnsblocker.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DnsQueryParserTest {

    // Nagłówek: identyfikator, flagi (RD), liczniki: pytania, odpowiedzi, authority, additional.
    private static final String HEADER = "1234 0100 0001 0000 0000 0000";
    private static final String HEADER_WITH_ADDITIONAL = "1234 0100 0001 0000 0000 0001";
    private static final String EXAMPLE_COM = "07 6578616d706c65 03 636f6d 00";
    private static final String TYPE_A_CLASS_IN = "0001 0001";

    @Test
    void readsPlainQuery() throws Exception {
        DnsQuery query = parse(HEADER, EXAMPLE_COM, TYPE_A_CLASS_IN);

        assertEquals(0x1234, query.id());
        assertEquals(0x0100, query.flags());
        assertEquals(new Question("example.com", 1, 1), query.question());
        assertEquals(29, query.questionEnd());
        assertFalse(query.hasEdns());
        assertEquals(512, query.udpPayloadSize());
        assertFalse(query.dnssecOk());
        assertFalse(query.checkingDisabled());
    }

    @Test
    void lowercasesName() throws Exception {
        assertEquals("example.com",
                parse(HEADER, "07 4578416d506c45 03 436f4d 00", TYPE_A_CLASS_IN).question().name());
    }

    @Test
    void readsRootDomainAsEmptyName() throws Exception {
        assertEquals("", parse(HEADER, "00", TYPE_A_CLASS_IN).question().name());
    }

    @Test
    void escapesDotInsideLabel() throws Exception {
        // Jedna etykieta "a.b", a nie dwie etykiety "a" i "b".
        assertEquals("a\\.b.com", parse(HEADER, "03 612e62 03 636f6d 00", TYPE_A_CLASS_IN).question().name());
    }

    @Test
    void readsCheckingDisabledFlag() throws Exception {
        assertTrue(parse("1234 0110 0001 0000 0000 0000", EXAMPLE_COM, TYPE_A_CLASS_IN).checkingDisabled());
    }

    @Test
    void readsEdnsSizeAndDnssecFlag() throws Exception {
        // OPT: pusta nazwa, typ 41, rozmiar 1232, flaga DO, brak danych.
        DnsQuery query = parse(HEADER_WITH_ADDITIONAL, EXAMPLE_COM, TYPE_A_CLASS_IN,
                "00 0029 04d0 00008000 0000");

        assertTrue(query.hasEdns());
        assertEquals(1232, query.udpPayloadSize());
        assertTrue(query.dnssecOk());
    }

    @Test
    void raisesTooSmallEdnsSizeTo512() throws Exception {
        DnsQuery query = parse(HEADER_WITH_ADDITIONAL, EXAMPLE_COM, TYPE_A_CLASS_IN,
                "00 0029 0064 00000000 0000");

        assertEquals(512, query.udpPayloadSize());
        assertFalse(query.dnssecOk());
    }

    @Test
    void followsCompressionPointerAndContinuesRightAfterIt() throws Exception {
        // Pierwszy rekord ma nazwę "wskaźnik na bajt 12", czyli na example.com z pytania.
        // Rekord OPT za nim odczytamy tylko wtedy, gdy parser wróci zaraz za wskaźnik.
        DnsQuery query = parse("1234 0100 0001 0000 0000 0002", EXAMPLE_COM, TYPE_A_CLASS_IN,
                "c00c 0001 0001 00000000 0004 01020304",
                "00 0029 04d0 00000000 0000");

        assertEquals(1232, query.udpPayloadSize());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "pusty pakiet,              ''",
            "za krótki nagłówek,        1234 0100 0001 0000 0000 00",
            "brak pytania,              1234 0100 0000 0000 0000 0000",
            "dwa pytania,               1234 0100 0002 0000 0000 0000 00 0001 0001 00 0001 0001",
            "brak nazwy,                1234 0100 0001 0000 0000 0000",
            "nazwa bez zakończenia,     1234 0100 0001 0000 0000 0000 03 636f6d",
            "etykieta dłuższa niż dane, 1234 0100 0001 0000 0000 0000 3f 636f6d",
            "nieznany rodzaj etykiety,  1234 0100 0001 0000 0000 0000 41 61 00 0001 0001",
            "brak klasy,                1234 0100 0001 0000 0000 0000 00 0001",
            "wskaźnik ucięty,           1234 0100 0001 0000 0000 0000 c0",
            "wskaźnik na siebie,        1234 0100 0001 0000 0000 0000 c00c 0001 0001",
            "wskaźniki na siebie,       1234 0100 0001 0000 0000 0000 c00e c00c 0001 0001",
            "wskaźnik do nagłówka,      1234 0100 0001 0000 0000 0000 c004 0001 0001",
            "brak obiecanego rekordu,   1234 0100 0001 0000 0000 0001 00 0001 0001",
            "rekord dłuższy niż pakiet, 1234 0100 0001 0000 0000 0001 00 0001 0001 00 0029 04d0 00000000 0005 00",
            "dwa rekordy OPT,           1234 0100 0001 0000 0000 0002 00 0001 0001 00 0029 04d0 00000000 0000 00 0029 04d0 00000000 0000"
    })
    void rejectsMalformedPacket(String description, String hex) {
        assertThrows(MalformedPacketException.class, () -> parse(hex));
    }

    @Test
    void acceptsNameOf255BytesAndRejectsLonger() throws Exception {
        String label63 = "3f" + "61".repeat(63);
        // 3 * 64 + 62 + bajt końca = 255
        String longest = label63.repeat(3) + "3d" + "61".repeat(61) + "00";
        String tooLong = label63.repeat(3) + "3e" + "61".repeat(62) + "00";

        assertEquals(253, parse(HEADER, longest, TYPE_A_CLASS_IN).question().name().length());
        assertThrows(MalformedPacketException.class, () -> parse(HEADER, tooLong, TYPE_A_CLASS_IN));
    }

    @Test
    void survivesRandomPackets() {
        Random random = new Random(20261227);
        byte[] valid = bytes(HEADER_WITH_ADDITIONAL, EXAMPLE_COM, TYPE_A_CLASS_IN, "00 0029 04d0 00008000 0000");

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int i = 0; i < 100_000; i++) {
                // Same losowe bajty prawie zawsze odpadają na nagłówku,
                // więc co drugi pakiet to poprawny z kilkoma uszkodzeniami.
                byte[] packet = i % 2 == 0 ? randomBytes(random) : damaged(valid, random);
                try {
                    DnsParser.parseQuery(packet);
                } catch (MalformedPacketException expected) {
                    // dozwolony wynik; każdy inny wyjątek przerwie test
                }
            }
        });
    }

    private static byte[] randomBytes(Random random) {
        byte[] packet = new byte[random.nextInt(601)];
        random.nextBytes(packet);
        return packet;
    }

    private static byte[] damaged(byte[] valid, Random random) {
        byte[] packet = valid.clone();
        for (int change = 0; change <= random.nextInt(4); change++) {
            packet[random.nextInt(packet.length)] = (byte) random.nextInt(256);
        }
        return packet;
    }

    private static DnsQuery parse(String... hexParts) throws MalformedPacketException {
        return DnsParser.parseQuery(bytes(hexParts));
    }

    private static byte[] bytes(String... hexParts) {
        return HexFormat.of().parseHex(String.join("", hexParts).replace(" ", ""));
    }
}
