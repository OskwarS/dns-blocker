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
        assertEquals(new Options(Options.Command.START, false, 5353, List.of(InetAddress.ofLiteral("192.0.2.1"), InetAddress.ofLiteral("2001:db8::1")),
                        URI.create("https://lists.example.com/hosts"), 8081),
                Options.parse("start", "--no-system-dns", "--port", "5353",
                        "--upstream", "192.0.2.1", "--upstream", "2001:db8::1",
                        "--list", "https://lists.example.com/hosts", "--panel-port", "8081"));
    }

    @Test
    void usesStandardPortsByDefault() {
        Options options = Options.parse("start", "--no-system-dns", "--upstream", "192.0.2.1");
        assertEquals(53, options.port());
        assertEquals(8080, options.panelPort());
    }

    @Test
    void changesSystemDnsByDefault() {
        Options options = Options.parse("start");
        assertEquals(Options.Command.START, options.command());
        assertEquals(true, options.systemDns());
        assertEquals(53, options.port());
        assertEquals(List.of(), options.upstreams()); // serwery poda Windows
    }

    @Test
    void readsOtherCommands() {
        assertEquals(Options.Command.RESTORE, Options.parse("restore").command());
        assertEquals(Options.Command.CHECK, Options.parse("check").command());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "stop",
            "start --port 5454",
            "start --no-system-dns",
            "start --no-system-dns --upstream dns.example.com",
            "start --no-system-dns --upstream",
            "start --upstream 127.0.0.1",
            "start --upstream ::1",
            "start --upstream 0.0.0.0",
            "restore --port 53",
            "check --no-system-dns",
            "start --no-system-dns --upstream 192.0.2.1 --port abc",
            "start --no-system-dns --upstream 192.0.2.1 --port 0",
            "start --no-system-dns --upstream 192.0.2.1 --port 65536",
            "start --no-system-dns --upstream 192.0.2.1 --panel-port x",
            "start --no-system-dns --upstream 192.0.2.1 --unknown",
            "start --no-system-dns --upstream 192.0.2.1 --list hosts.txt",
            "start --no-system-dns --upstream 192.0.2.1 --list ftp://example.com/hosts"
    })
    void rejectsWrongArguments(String line) {
        assertThrows(IllegalArgumentException.class, () -> Options.parse(line.split(" ")));
    }
}
