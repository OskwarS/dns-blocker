package dnsblocker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.windows.AdapterDns;
import dnsblocker.windows.CommandRunner;
import dnsblocker.windows.FakeSystemDns;
import dnsblocker.windows.PortOwner;
import dnsblocker.windows.StateFile;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SystemCheckTest {
    @TempDir
    Path dir;
    private final FakeSystemDns dns = new FakeSystemDns(
            new AdapterDns("a", "Wi-Fi", List.of(), List.of(), List.of("172.20.10.1"), List.of("fe80::1%12")),
            new AdapterDns("b", "Ethernet", List.of("192.0.2.1"), List.of(), List.of("192.0.2.1"), List.of()),
            new AdapterDns("c", "Wirtualna", List.of(), List.of(), List.of(), List.of("fec0:0:0:ffff::1")));

    private String check(String netstat) throws Exception {
        PortOwner owner = new PortOwner(command -> new CommandRunner.Result(0, netstat, ""));
        return SystemCheck.describe(dns, owner, new StateFile(dir.resolve("state")), true);
    }

    @Test
    void describesAdaptersAndFreePort() throws Exception {
        assertEquals("""
                Uprawnienia administratora: tak
                Port 53: wolny
                Zapisane ustawienia do przywrócenia: brak
                Karty sieciowe:
                  Wi-Fi: automatycznie, 172.20.10.1, fe80::1%12
                  Ethernet: ręcznie, 192.0.2.1
                  Wirtualna: bez serwera DNS, zostanie pominięta
                """, check(""));
        assertEquals(List.of(), dns.operations);
    }

    @Test
    void warnsAboutTakenPortLeftoverStateAndLoopback() throws Exception {
        new StateFile(dir.resolve("state")).save(dns.activeAdapters().subList(0, 1));
        dns.setManual("a", List.of("127.0.0.1"), List.of("::1"));

        String text = check("  UDP    0.0.0.0:53    *:*    999999991\n");
        assertTrue(text.contains("Port 53: zajmuje go PID 999999991"), text);
        assertTrue(text.contains("do przywrócenia: Wi-Fi"), text);
        assertTrue(text.contains("Wi-Fi: używa DNS na tym komputerze"), text);
    }
}
