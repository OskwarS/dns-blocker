package dnsblocker.protocol;

import static dnsblocker.testing.Packets.AAAA_IN;
import static dnsblocker.testing.Packets.A_IN;
import static dnsblocker.testing.Packets.EXAMPLE_COM;
import static dnsblocker.testing.Packets.HTTPS_IN;
import static dnsblocker.testing.Packets.bytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ResponseBuilderTest {
    private static final String HEADER = "1234 0100 0001 0000 0000 0000";
    private static final String MIXED_CASE = "07 4578416d506c45 03 436f4d 00";

    @Test
    void blocksTypeAWithZeroAddressAndKeepsNameCase() throws Exception {
        assertArrayEquals(
                bytes("1234 8180 0001 0001 0000 0000", MIXED_CASE, A_IN,
                        "c00c 0001 0001 0000003c 0004 00000000"),
                blocked(HEADER, MIXED_CASE, A_IN));
    }

    @Test
    void blocksTypeAaaaWithZeroAddress() throws Exception {
        assertArrayEquals(
                bytes("1234 8180 0001 0001 0000 0000", EXAMPLE_COM, AAAA_IN,
                        "c00c 001c 0001 0000003c 0010 00000000000000000000000000000000"),
                blocked(HEADER, EXAMPLE_COM, AAAA_IN));
    }

    @Test
    void blocksOtherTypesWithEmptyAnswer() throws Exception {
        assertArrayEquals(
                bytes("1234 8180 0001 0000 0000 0000", EXAMPLE_COM, HTTPS_IN),
                blocked(HEADER, EXAMPLE_COM, HTTPS_IN));
    }

    @Test
    void doesNotInventAddressForOtherClass() throws Exception {
        assertArrayEquals(
                bytes("1234 8180 0001 0000 0000 0000", EXAMPLE_COM, "0001 0003"),
                blocked(HEADER, EXAMPLE_COM, "0001 0003"));
    }

    @Test
    void answersEdnsQueryWithOwnOptRecord() throws Exception {
        // Klient podaje 4096 i flagę DO; my podajemy własny limit 1232 i powtarzamy DO.
        assertArrayEquals(
                bytes("1234 8180 0001 0001 0000 0001", EXAMPLE_COM, A_IN,
                        "c00c 0001 0001 0000003c 0004 00000000",
                        "00 0029 04d0 00008000 0000"),
                blocked("1234 0100 0001 0000 0000 0001", EXAMPLE_COM, A_IN,
                        "00 0029 1000 00008000 0000"));
    }

    @Test
    void copiesOnlyRequestFlagsThatBelongInResponse() throws Exception {
        // Bez RD, z CD i AD: CD wraca, AD nie, bo sami niczego nie zweryfikowaliśmy.
        assertArrayEquals(
                bytes("1234 8090 0001 0000 0000 0000", EXAMPLE_COM, HTTPS_IN),
                blocked("1234 0030 0001 0000 0000 0000", EXAMPLE_COM, HTTPS_IN));
    }

    @Test
    void buildsErrorWithGivenCode() throws Exception {
        byte[] query = bytes(HEADER, EXAMPLE_COM, A_IN);

        assertArrayEquals(
                bytes("1234 8182 0001 0000 0000 0000", EXAMPLE_COM, A_IN),
                ResponseBuilder.error(query, DnsParser.parseQuery(query), 2));
    }

    @Test
    void buildsFormatErrorFromHeaderAlone() {
        assertArrayEquals(
                bytes("1234 8181 0000 0000 0000 0000"),
                ResponseBuilder.formatError(bytes("1234 0100 0001 0000 0000 0000 3f 61")));
    }

    @Test
    void refusesFormatErrorWithoutFullHeader() {
        assertThrows(IllegalArgumentException.class, () -> ResponseBuilder.formatError(bytes("1234 01")));
    }

    @Test
    void truncatesToHeaderAndQuestion() {
        byte[] response = bytes("1234 8180 0001 0001 0002 0003", EXAMPLE_COM, A_IN,
                "c00c 0001 0001 0000012c 0004 01020304");
        byte[] before = response.clone();

        assertArrayEquals(bytes("1234 8380 0001 0000 0000 0000", EXAMPLE_COM, A_IN),
                ResponseBuilder.truncated(response, 29));
        assertArrayEquals(before, response); // oryginał może leżeć w cache
    }

    private static byte[] blocked(String... hexParts) throws MalformedPacketException {
        byte[] query = bytes(hexParts);
        return ResponseBuilder.blocked(query, DnsParser.parseQuery(query));
    }
}
