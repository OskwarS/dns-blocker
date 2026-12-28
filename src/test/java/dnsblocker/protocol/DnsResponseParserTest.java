package dnsblocker.protocol;

import static dnsblocker.protocol.RecordInfo.Section.ADDITIONAL;
import static dnsblocker.protocol.RecordInfo.Section.ANSWER;
import static dnsblocker.protocol.RecordInfo.Section.AUTHORITY;
import static dnsblocker.testing.Packets.A_IN;
import static dnsblocker.testing.Packets.EXAMPLE_COM;
import static dnsblocker.testing.Packets.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class DnsResponseParserTest {

    @Test
    void readsTwoAnswersWithCompressedNames() throws Exception {
        DnsResponse response = parse("1234 8180 0001 0002 0000 0000", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 0000012c 0004 01020304",
                "c00c 0001 0001 0000003c 0004 05060708");

        assertEquals(0x1234, response.id());
        assertEquals(0x8180, response.flags());
        assertEquals(0, response.rcode());
        assertFalse(response.truncated());
        assertEquals(new Question("example.com", 1, 1), response.question());
        assertEquals(29, response.questionEnd());
        assertEquals(List.of(
                new RecordInfo(ANSWER, 1, 300, 35, 41, 4),
                new RecordInfo(ANSWER, 1, 60, 51, 57, 4)), response.records());
    }

    @Test
    void readsNxdomainWithSoa() throws Exception {
        // SOA: dwie puste nazwy i pięć liczb po 4 bajty; ostatnia to MINIMUM.
        DnsResponse response = parse("1234 8183 0001 0000 0001 0000", EXAMPLE_COM, A_IN,
                "c014 0006 0001 00000384 0016 00 00 00000001 00000002 00000003 00000004 0000012c");

        assertEquals(3, response.rcode());
        assertEquals(List.of(new RecordInfo(AUTHORITY, 6, 900, 35, 41, 22)), response.records());
    }

    @Test
    void assignsRecordsToSections() throws Exception {
        DnsResponse response = parse("1234 8180 0001 0001 0001 0001", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 0000012c 0004 01020304",
                "c00c 0002 0001 0000012c 0001 00",
                "00 0029 04d0 00008000 0000");

        assertEquals(List.of(ANSWER, AUTHORITY, ADDITIONAL),
                response.records().stream().map(RecordInfo::section).toList());
        assertEquals(0x8000, response.records().get(2).ttl()); // w OPT to flagi, nie czas
    }

    @Test
    void readsTruncatedFlag() throws Exception {
        assertTrue(parse("1234 8380 0001 0000 0000 0000", EXAMPLE_COM, A_IN).truncated());
    }

    @Test
    void treatsTtlWithHighestBitAsZero() throws Exception {
        DnsResponse response = parse("1234 8180 0001 0001 0000 0000", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 80000001 0004 01020304");

        assertEquals(0, response.records().getFirst().ttl());
    }

    @Test
    void rejectsRecordLongerThanPacket() {
        assertThrows(MalformedPacketException.class,
                () -> parse("1234 8180 0001 0001 0000 0000", EXAMPLE_COM, A_IN,
                        "c00c 0001 0001 0000012c 0005 01020304"));
    }

    private static DnsResponse parse(String... hexParts) throws MalformedPacketException {
        return DnsParser.parseResponse(bytes(hexParts));
    }
}
