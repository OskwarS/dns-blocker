package dnsblocker.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.windows.CommandRunner.Result;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PowerShellSystemDnsTest {
    private static final String GUID = "{0F1E2D3C-1111-2222-3333-444455556666}";
    private static final Result OK = new Result(0, "", "");
    private static final Result NOT_FOUND = new Result(1, "", "ERROR: The system was unable to find the key");

    private static final Result OTHER_KEYS = new Result(0,
            "HKEY_LOCAL_MACHINE\\SYSTEM\\...\\Interfaces\\{99999999-1111-2222-3333-444455556666}\r\n", "");

    private final List<List<String>> commands = new ArrayList<>();
    private final Deque<Result> results = new ArrayDeque<>();
    private final PowerShellSystemDns dns = new PowerShellSystemDns(command -> {
        commands.add(command);
        return results.remove();
    });

    @Test
    void readsActiveAdapters() throws Exception {
        results.add(new Result(0, """
                jakiś komunikat, który nie jest kartą
                ADAPTER\t{A}\t\t\t172.20.10.1\tfe80::c6a:1%12\tWi-Fi\r
                ADAPTER\t{B}\t192.168.1.1,192.168.68.1\t\t192.168.1.1,192.168.68.1\t\tPołączenie 'domowe'
                ADAPTER\t{C}\t\t\t\tfec0:0:0:ffff::1,fec0:0:0:ffff::2\tEthernet 2
                """, ""));

        assertEquals(List.of(
                new AdapterDns("{A}", "Wi-Fi", List.of(), List.of(), List.of("172.20.10.1"), List.of("fe80::c6a:1%12")),
                new AdapterDns("{B}", "Połączenie 'domowe'", List.of("192.168.1.1", "192.168.68.1"), List.of(),
                        List.of("192.168.1.1", "192.168.68.1"), List.of()),
                new AdapterDns("{C}", "Ethernet 2", List.of(), List.of(), List.of(),
                        List.of("fec0:0:0:ffff::1", "fec0:0:0:ffff::2"))), dns.activeAdapters());
    }

    @Test
    void readsManualServersOfOneAdapterFromRegistry() throws Exception {
        results.add(new Result(0, """

                HKEY_LOCAL_MACHINE\\SYSTEM\\CurrentControlSet\\Services\\Tcpip\\Parameters\\Interfaces\\%s
                    EnableDHCP    REG_DWORD    0x1
                    NameServer    REG_SZ    192.168.1.1,192.168.68.1
                    DhcpNameServer    REG_SZ    172.20.10.1
                """.formatted(GUID), ""));
        results.add(new Result(0, "\r\n    NameServer    REG_SZ    \r\n", ""));

        AdapterDns adapter = dns.find(GUID).orElseThrow();
        assertEquals(List.of("192.168.1.1", "192.168.68.1"), adapter.manualV4());
        assertEquals(List.of(), adapter.manualV6());
        assertTrue(commands.get(0).toString().contains("Tcpip\\Parameters\\Interfaces\\" + GUID));
        assertTrue(commands.get(1).toString().contains("Tcpip6\\Parameters\\Interfaces\\" + GUID));
    }

    @Test
    void acceptsServersSeparatedBySpaces() throws Exception {
        results.add(new Result(0, "    NameServer    REG_SZ    1.1.1.1 8.8.8.8\n", ""));
        results.addAll(List.of(NOT_FOUND, OTHER_KEYS));

        assertEquals(List.of("1.1.1.1", "8.8.8.8"), dns.find(GUID).orElseThrow().manualV4());
    }

    @Test
    void reportsUnknownAdapter() throws Exception {
        results.addAll(List.of(NOT_FOUND, OTHER_KEYS, NOT_FOUND, OTHER_KEYS));

        assertEquals(Optional.empty(), dns.find(GUID));
    }

    @Test
    void pointsAdapterToLoopbackById() throws Exception {
        results.add(OK);
        dns.useLoopback(adapter(GUID, "Wi-Fi'; Remove-Item C:\\ #", List.of(), List.of()));

        String script = script(0);
        assertTrue(script.contains("'" + GUID + "'"), script);
        assertTrue(script.contains("-ServerAddresses '127.0.0.1','::1'"), script);
        assertFalse(script.contains("Remove-Item"), script); // nazwa karty nie trafia do polecenia
    }

    @Test
    void restoresAutomaticMode() throws Exception {
        results.add(OK);
        dns.restore(adapter(GUID, "Wi-Fi", List.of(), List.of()));

        assertTrue(script(0).contains("-ResetServerAddresses"), script(0));
        assertFalse(script(0).contains("-ServerAddresses"), script(0));
    }

    @Test
    void restoresManualServersOfBothFamilies() throws Exception {
        results.add(OK);
        dns.restore(adapter(GUID, "Ethernet", List.of("192.168.1.1", "192.168.68.1"), List.of("2001:db8::1")));

        String script = script(0);
        assertTrue(script.indexOf("-ResetServerAddresses") < script.indexOf("-ServerAddresses"), script);
        assertTrue(script.contains("-ServerAddresses '192.168.1.1','192.168.68.1','2001:db8::1'"), script);
        // Karty odłączonej polecenie nie obsłuży, więc zostaje zapis w rejestrze.
        assertTrue(script.contains("-Value '192.168.1.1,192.168.68.1'"), script);
        assertTrue(script.contains("-Value '2001:db8::1'"), script);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Wi-Fi", "{A}'; calc; '", "{0F1E2D3C-1111-2222-3333-444455556666}' -or '1"})
    void refusesSuspiciousId(String id) {
        AdapterDns adapter = adapter(id, "x", List.of(), List.of());
        assertThrows(IOException.class, () -> dns.useLoopback(adapter));
        assertThrows(IOException.class, () -> dns.restore(adapter));
        assertThrows(IOException.class, () -> dns.find(id));
        assertEquals(List.of(), commands);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.1.1.1'; calc; '", "dns.example.com", "$(calc)", "1:2:3"})
    void refusesSuspiciousServer(String server) {
        assertThrows(IOException.class, () -> dns.restore(adapter(GUID, "x", List.of(server), List.of())));
        assertThrows(IOException.class, () -> dns.restore(adapter(GUID, "x", List.of(), List.of(server))));
        assertEquals(List.of(), commands);
    }

    @Test
    void passesOnSystemError() {
        results.add(new Result(1, "", "Odmowa dostępu.\r\n"));

        IOException e = assertThrows(IOException.class,
                () -> dns.useLoopback(adapter(GUID, "Wi-Fi", List.of(), List.of())));
        assertTrue(e.getMessage().contains("Odmowa dostępu."), e.getMessage());
    }

    @Test
    void recognizesAdministrator() throws Exception {
        results.addAll(List.of(OK, new Result(1, "", "Access is denied.")));

        assertTrue(dns.isAdministrator());
        assertFalse(dns.isAdministrator());
    }

    private static AdapterDns adapter(String id, String name, List<String> v4, List<String> v6) {
        return new AdapterDns(id, name, v4, v6, List.of(), List.of());
    }

    private String script(int index) {
        List<String> command = commands.get(index);
        assertTrue(command.getFirst().endsWith("\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"), command.toString());
        assertEquals("-EncodedCommand", command.get(command.size() - 2));
        return new String(Base64.getDecoder().decode(command.getLast()), StandardCharsets.UTF_16LE);
    }

    /** Uznanie karty za usuniętą kasuje zapis jej ustawień, więc zwykły błąd odczytu nie wystarcza. */
    @Test
    void readFailureDoesNotMeanAdapterIsGone() {
        results.addAll(List.of(NOT_FOUND,
                new Result(0, "HKEY_LOCAL_MACHINE\\...\\Interfaces\\" + GUID.toLowerCase() + "\r\n", "")));
        assertThrows(IOException.class, () -> dns.find(GUID));

        results.clear();
        results.addAll(List.of(new Result(0xC0000142, "", ""), new Result(0xC0000142, "", "")));
        assertThrows(IOException.class, () -> dns.find(GUID));
    }
}
