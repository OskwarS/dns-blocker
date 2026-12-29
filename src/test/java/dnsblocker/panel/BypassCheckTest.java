package dnsblocker.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BypassCheckTest {
    private final BypassCheck check = new BypassCheck();

    @Test
    void seesTokenOnlyAfterDnsQuery() {
        String token = check.newToken();
        String other = check.newToken();
        assertNotEquals(token, other);
        assertFalse(check.wasSeen(token));

        assertTrue(check.observe(token + ".check.dnsblocker.test"));

        assertTrue(check.wasSeen(token));
        assertFalse(check.wasSeen(other));
    }

    @Test
    void claimsOnlyItsOwnDomain() {
        assertTrue(check.observe("unknown.check.dnsblocker.test"));
        assertFalse(check.wasSeen("unknown"));
        assertFalse(check.observe("example.com"));
        assertFalse(check.observe("evilcheck.dnsblocker.test"));
        assertFalse(check.observe("check.dnsblocker.test.example.com"));
    }

    @Test
    void forgetsOldestTokenAboveHundred() {
        String first = check.newToken();
        String second = check.newToken();
        for (int i = 0; i < 99; i++) {
            check.newToken();
        }
        check.observe(first + ".check.dnsblocker.test");
        check.observe(second + ".check.dnsblocker.test");

        assertFalse(check.wasSeen(first));
        assertTrue(check.wasSeen(second));
    }

    @Test
    void tokenIsValidDomainLabel() {
        assertEquals("", check.newToken().replaceAll("[0-9a-f]{16}", ""));
        assertEquals(16, check.newToken().length());
    }
}
