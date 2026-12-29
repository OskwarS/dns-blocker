package dnsblocker.panel;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sprawdza, czy przeglądarka pyta o adresy nas, czy omija bloker szyfrowanym DNS.
 *
 * <p>Strona panelu odwołuje się do jednorazowej nazwy {@code <token>.check.dnsblocker.test}.
 * Jeśli zapytanie o nią do nas dotarło, przeglądarka korzysta z blokera.
 */
public final class BypassCheck {
    /** Końcówka .test jest zarezerwowana (RFC 6761), więc nigdy nie będzie prawdziwą domeną. */
    private static final String SUFFIX = ".check.dnsblocker.test";
    private static final int MAX_TOKENS = 100;
    private static final int TOKEN_BYTES = 8;

    private final SecureRandom random = new SecureRandom();
    /** Token i informacja, czy przyszło o niego zapytanie. Dostęp tylko z metod synchronized. */
    private final Map<String, Boolean> tokens = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_TOKENS;
        }
    };

    public synchronized String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        tokens.put(token, false);
        return token;
    }

    /** Zwraca true, gdy nazwa służy do sprawdzania i nie wolno jej przekazać dalej. */
    public boolean observe(String name) {
        if (!name.endsWith(SUFFIX)) {
            return false;
        }
        String token = name.substring(0, name.length() - SUFFIX.length());
        synchronized (this) {
            tokens.replace(token, true); // nieznanego tokenu nie dodaje
        }
        return true;
    }

    public synchronized boolean wasSeen(String token) {
        return tokens.getOrDefault(token, false);
    }
}
