package dnsblocker.protocol;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Buduje odpowiedzi, których nie bierzemy z serwera nadrzędnego. */
public final class ResponseBuilder {
    private static final int HEADER_LENGTH = 12;
    private static final int TYPE_A = 1;
    private static final int TYPE_AAAA = 28;
    private static final int TYPE_OPT = 41;
    private static final int CLASS_IN = 1;
    private static final int RCODE_FORMAT_ERROR = 1;
    private static final int BLOCKED_TTL_SECONDS = 60;
    private static final int OWN_UDP_PAYLOAD = 1232;
    private static final int OPT_LENGTH = 11;
    /** Wskaźnik kompresji na bajt 12, czyli na nazwę z pytania. */
    private static final short POINTER_TO_QUESTION = (short) 0xC00C;

    private static final int FLAG_RESPONSE = 0x8000;
    private static final int FLAG_TRUNCATED = 0x0200;
    private static final int FLAG_RECURSION_AVAILABLE = 0x0080;
    /** Kod operacji oraz flagi RD i CD odsyłamy takie, jakie przyszły. */
    private static final int COPIED_FLAGS = 0x7800 | 0x0100 | 0x0010;

    private ResponseBuilder() {
    }

    /** Adres zerowy dla A i AAAA, pusta odpowiedź dla pozostałych typów. */
    public static byte[] blocked(byte[] query, DnsQuery parsed) {
        Question question = parsed.question();
        int addressLength = question.dnsClass() != CLASS_IN ? 0 : switch (question.type()) {
            case TYPE_A -> 4;
            case TYPE_AAAA -> 16;
            default -> 0;
        };
        return build(query, parsed, 0, addressLength);
    }

    /** Odpowiedź bez rekordów, z podanym kodem błędu, np. 2 = SERVFAIL, 3 = NXDOMAIN. */
    public static byte[] error(byte[] query, DnsQuery parsed, int rcode) {
        return build(query, parsed, rcode, 0);
    }

    /** FORMERR z samym nagłówkiem, bo pytania nie udało się odczytać. */
    public static byte[] formatError(byte[] query) {
        if (query.length < HEADER_LENGTH) {
            throw new IllegalArgumentException("Bez pełnego nagłówka nie da się odpowiedzieć");
        }
        ByteBuffer response = ByteBuffer.allocate(HEADER_LENGTH);
        response.put(query, 0, 2);
        response.putShort(responseFlags(ByteBuffer.wrap(query).getShort(2), RCODE_FORMAT_ERROR));
        return response.array();
    }

    /** Zostawia nagłówek i pytanie z flagą TC, żeby klient ponowił zapytanie po TCP. */
    public static byte[] truncated(byte[] response, int questionEnd) {
        byte[] result = Arrays.copyOf(response, questionEnd);
        ByteBuffer header = ByteBuffer.wrap(result);
        header.putShort(2, (short) (header.getShort(2) | FLAG_TRUNCATED));
        Arrays.fill(result, 6, HEADER_LENGTH, (byte) 0);
        return result;
    }

    private static byte[] build(byte[] query, DnsQuery parsed, int rcode, int addressLength) {
        boolean hasAnswer = addressLength > 0;
        int answerLength = hasAnswer ? 12 + addressLength : 0;
        int optLength = parsed.hasEdns() ? OPT_LENGTH : 0;

        // ByteBuffer zapisuje domyślnie w kolejności big-endian, czyli tak jak DNS.
        ByteBuffer response = ByteBuffer.allocate(parsed.questionEnd() + answerLength + optLength);
        response.putShort((short) parsed.id());
        response.putShort(responseFlags(parsed.flags(), rcode));
        response.putShort((short) 1);
        response.putShort((short) (hasAnswer ? 1 : 0));
        response.putShort((short) 0);
        response.putShort((short) (parsed.hasEdns() ? 1 : 0));
        // Pytanie kopiujemy bajt po bajcie, więc wielkość liter zostaje taka jak u klienta.
        response.put(query, HEADER_LENGTH, parsed.questionEnd() - HEADER_LENGTH);

        if (hasAnswer) {
            response.putShort(POINTER_TO_QUESTION);
            response.putShort((short) parsed.question().type());
            response.putShort((short) CLASS_IN);
            response.putInt(BLOCKED_TTL_SECONDS);
            response.putShort((short) addressLength);
            response.position(response.position() + addressLength); // nowy bufor jest już wypełniony zerami
        }
        if (parsed.hasEdns()) {
            response.put((byte) 0);
            response.putShort((short) TYPE_OPT);
            response.putShort((short) OWN_UDP_PAYLOAD);
            response.putInt(parsed.dnssecOk() ? 0x8000 : 0);
            response.putShort((short) 0);
        }
        return response.array();
    }

    private static short responseFlags(int queryFlags, int rcode) {
        return (short) (FLAG_RESPONSE | queryFlags & COPIED_FLAGS | FLAG_RECURSION_AVAILABLE | rcode);
    }
}
