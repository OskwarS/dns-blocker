package dnsblocker.protocol;

/**
 * Zamienia bajty komunikatu DNS (RFC 1035) na obiekty.
 *
 * <p>Pakiet pochodzi z sieci, więc żadnej długości ani pozycji z jego wnętrza nie wolno ufać:
 * każdy odczyt sprawdza granice i w razie błędu zgłasza {@link MalformedPacketException}.
 */
public final class DnsParser {
    private static final int HEADER_LENGTH = 12;
    private static final int MAX_NAME_LENGTH = 255;
    private static final int MIN_UDP_PAYLOAD = 512;
    private static final int TYPE_OPT = 41;
    private static final int FLAG_CHECKING_DISABLED = 0x0010;
    private static final long EDNS_FLAG_DNSSEC_OK = 0x8000;

    private DnsParser() {
    }

    public static DnsQuery parseQuery(byte[] packet) throws MalformedPacketException {
        requireAvailable(packet, 0, HEADER_LENGTH);
        int id = readUint16(packet, 0);
        int flags = readUint16(packet, 2);
        int questionCount = readUint16(packet, 4);
        int recordCount = readUint16(packet, 6) + readUint16(packet, 8) + readUint16(packet, 10);
        if (questionCount != 1) {
            throw new MalformedPacketException("Oczekiwano jednego pytania, jest: " + questionCount);
        }

        ParsedName name = readName(packet, HEADER_LENGTH);
        int type = readUint16(packet, name.end());
        int dnsClass = readUint16(packet, name.end() + 2);
        int questionEnd = name.end() + 4;

        boolean hasEdns = false;
        int udpPayloadSize = MIN_UDP_PAYLOAD;
        boolean dnssecOk = false;
        int position = questionEnd;
        for (int i = 0; i < recordCount; i++) {
            int fields = readName(packet, position).end();
            int recordType = readUint16(packet, fields);
            int dataLength = readUint16(packet, fields + 8);
            if (recordType == TYPE_OPT) {
                if (hasEdns) {
                    throw new MalformedPacketException("Więcej niż jeden rekord OPT");
                }
                // OPT używa zwykłych pól inaczej: klasa to rozmiar pakietu, a TTL to flagi.
                hasEdns = true;
                udpPayloadSize = Math.max(MIN_UDP_PAYLOAD, readUint16(packet, fields + 2));
                dnssecOk = (readUint32(packet, fields + 4) & EDNS_FLAG_DNSSEC_OK) != 0;
            }
            requireAvailable(packet, fields + 10, dataLength);
            position = fields + 10 + dataLength;
        }

        return new DnsQuery(id, flags, new Question(name.value(), type, dnsClass), questionEnd,
                hasEdns, udpPayloadSize, dnssecOk, (flags & FLAG_CHECKING_DISABLED) != 0);
    }

    /** Nazwa oraz pozycja pierwszego bajtu za nią w miejscu, od którego zaczęto czytać. */
    private record ParsedName(String value, int end) {
    }

    private static ParsedName readName(byte[] packet, int start) throws MalformedPacketException {
        StringBuilder name = new StringBuilder();
        int position = start;
        int fragmentStart = start;
        int end = -1; // znany dopiero po bajcie końca albo po pierwszym wskaźniku
        int nameLength = 1; // bajt końca też się liczy

        while (true) {
            int length = readUint8(packet, position);
            switch (length & 0xC0) {
                case 0x00 -> {
                    if (length == 0) {
                        return new ParsedName(name.toString(), end == -1 ? position + 1 : end);
                    }
                    nameLength += 1 + length;
                    if (nameLength > MAX_NAME_LENGTH) {
                        throw new MalformedPacketException("Nazwa dłuższa niż 255 bajtów");
                    }
                    requireAvailable(packet, position + 1, length);
                    if (!name.isEmpty()) {
                        name.append('.');
                    }
                    appendLabel(name, packet, position + 1, length);
                    position += 1 + length;
                }
                case 0xC0 -> {
                    int target = readUint16(packet, position) & 0x3FFF;
                    // Skok tylko wstecz: pozycja stale maleje, więc pętla jest niemożliwa.
                    if (target < HEADER_LENGTH || target >= fragmentStart) {
                        throw new MalformedPacketException("Niedozwolony wskaźnik kompresji: " + target);
                    }
                    if (end == -1) {
                        end = position + 2;
                    }
                    position = target;
                    fragmentStart = target;
                }
                default -> throw new MalformedPacketException("Nieznany rodzaj etykiety");
            }
        }
    }

    private static void appendLabel(StringBuilder name, byte[] packet, int start, int length) {
        for (int i = start; i < start + length; i++) {
            char c = (char) (packet[i] & 0xFF);
            if (c == '.' || c == '\\') {
                name.append('\\');
            }
            name.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
    }

    // Bajt w Javie ma znak (-128..127), dlatego & 0xFF zamienia go na 0..255.
    private static int readUint8(byte[] packet, int offset) throws MalformedPacketException {
        requireAvailable(packet, offset, 1);
        return packet[offset] & 0xFF;
    }

    // Liczby w protokołach sieciowych zaczynają się od najstarszego bajtu (big-endian).
    private static int readUint16(byte[] packet, int offset) throws MalformedPacketException {
        requireAvailable(packet, offset, 2);
        return (packet[offset] & 0xFF) << 8 | (packet[offset + 1] & 0xFF);
    }

    private static long readUint32(byte[] packet, int offset) throws MalformedPacketException {
        return (long) readUint16(packet, offset) << 16 | readUint16(packet, offset + 2);
    }

    private static void requireAvailable(byte[] packet, int offset, int length) throws MalformedPacketException {
        if (offset + length > packet.length) {
            throw new MalformedPacketException("Pakiet ucięty na pozycji " + packet.length);
        }
    }
}
