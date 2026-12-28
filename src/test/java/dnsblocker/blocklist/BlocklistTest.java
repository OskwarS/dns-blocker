package dnsblocker.blocklist;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BlocklistTest {
    private final Blocklist blocklist = new Blocklist(
            new HashDomainSet(Set.of("ads.example.com")),
            new HashDomainSet(Set.of("ok.ads.example.com")));

    @ParameterizedTest
    @CsvSource({
            "ads.example.com,        true",
            "a.b.ads.example.com,    true",
            "example.com,            false",
            "badads.example.com,     false",
            "ads.example.com.org,    false",
            "ok.ads.example.com,     false",
            "sub.ok.ads.example.com, false",
            "notok.ads.example.com,  true",
            "com,                    false",
            "'',                     false",
            // Kropka po ukośniku należy do etykiety, więc to nie jest subdomena ads.example.com.
            "x\\.ads.example.com,    false",
            // Podwójny ukośnik to zwykły znak \\, a kropka za nim rozdziela etykiety.
            "x\\\\.ads.example.com,  true"
    })
    void matchesDomainAndItsSubdomains(String name, boolean blocked) {
        assertEquals(blocked, blocklist.isBlocked(name));
    }

    @Test
    void doesNotChangeWithSourceSet() {
        Set<String> source = new HashSet<>(Set.of("ads.example.com"));
        HashDomainSet domains = new HashDomainSet(source);
        source.clear();

        assertEquals(1, domains.size());
    }
}
