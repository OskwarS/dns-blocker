package dnsblocker.blocklist;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BlocklistParserTest {

    @Test
    void readsHostsFormatAndPlainDomains() throws Exception {
        assertEquals(Set.of("ads.example.com", "a.example.net", "b.example.net", "tracker.example.org"), parse("""
                # komentarz ads.ignored.example

                0.0.0.0 ads.example.com
                127.0.0.1\ta.example.net   b.example.net # komentarz na końcu
                tracker.example.org
                """));
    }

    @Test
    void normalizesCaseAndTrailingDot() throws Exception {
        assertEquals(Set.of("ads.example.com"), parse("0.0.0.0 ADS.Example.com.\nads.example.com\n"));
    }

    @Test
    void ignoresByteOrderMarkFromWindowsEditors() throws Exception {
        assertEquals(Set.of("ads.example.com"), parse("\uFEFFads.example.com\n"));
    }

    @Test
    void skipsLocalNamesAndAddresses() throws Exception {
        assertEquals(Set.of(), parse("""
                127.0.0.1 localhost
                ::1 ip6-localhost
                fe80::1%lo0 localhost
                0.0.0.0 0.0.0.0
                192.0.2.1
                """));
    }

    @Test
    void skipsLinesThatAreNotDomains() throws Exception {
        assertEquals(Set.of(), parse("""
                <!DOCTYPE html>
                <a href="https://login.example.com">
                Zaloguj się na example.com
                *.example.com
                a..example.com
                .example.com
                """ + "a".repeat(64) + ".example.com\n"));
    }

    private static Set<String> parse(String text) throws Exception {
        return BlocklistParser.parse(new BufferedReader(new StringReader(text)));
    }
}
