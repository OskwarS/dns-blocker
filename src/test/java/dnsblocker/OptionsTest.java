package dnsblocker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OptionsTest {

    @Test
    void readsPortAndUpstreamsInOrder() {
        assertEquals(new Options(5353, List.of(InetAddress.ofLiteral("192.0.2.1"), InetAddress.ofLiteral("2001:db8::1")),
                        URI.create("https://lists.example.com/hosts")),
                Options.parse("start", "--no-system-dns", "--port", "5353",
                        "--upstream", "192.0.2.1", "--upstream", "2001:db8::1",
                        "--list", "https://lists.example.com/hosts"));
    }

    @Test
    void usesDnsPortByDefault() {
        assertEquals(53, Options.parse("start", "--no-system-dns", "--upstream", "192.0.2.1").port());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "stop",
            "start --upstream 192.0.2.1",
            "start --no-system-dns",
            "start --no-system-dns --upstream dns.example.com",
            "start --no-system-dns --upstream",
            "start --no-system-dns --upstream 192.0.2.1 --port abc",
            "start --no-system-dns --upstream 192.0.2.1 --port 0",
            "start --no-system-dns --upstream 192.0.2.1 --port 65536",
            "start --no-system-dns --upstream 192.0.2.1 --unknown",
            "start --no-system-dns --upstream 192.0.2.1 --list hosts.txt",
            "start --no-system-dns --upstream 192.0.2.1 --list ftp://example.com/hosts"
    })
    void rejectsWrongArguments(String line) {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(line.split(" ")));
    }
}
