package dnsblocker.windows;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DnsSwitcherTest {
    /** Ręczne IPv4, automatyczne IPv6. */
    private static final AdapterDns ETHERNET = new AdapterDns("eth", "Ethernet",
            List.of("192.168.1.1", "192.168.68.1"), List.of(), List.of("192.168.1.1", "192.168.68.1"), List.of());
    private static final AdapterDns WIFI = new AdapterDns("wifi", "Wi-Fi",
            List.of(), List.of(), List.of("172.20.10.1"), List.of("fe80::1%12"));
    /** Tylko puste adresy domyślne Windows. */
    private static final AdapterDns VIRTUAL = new AdapterDns("virt", "Ethernet 2",
            List.of(), List.of(), List.of(), List.of("fec0:0:0:ffff::1", "fec0:0:0:ffff::2", "fec0:0:0:ffff::3"));

    @TempDir
    Path dir;
    private final FakeSystemDns dns = new FakeSystemDns(ETHERNET, WIFI, VIRTUAL);
    private final Map<String, AdapterDns> before = Map.copyOf(dns.adapters);
    private StateFile state;
    private DnsSwitcher switcher;

    private DnsSwitcher open() throws IOException {
        state = new StateFile(dir.resolve("state"));
        switcher = DnsSwitcher.open(dns, state, dir.resolve("lock"));
        return switcher;
    }

    @AfterEach
    void releaseLock() throws IOException {
        if (switcher != null) {
            dns.failingRestore.clear();
            dns.ignoringRestore.clear();
            switcher.close();
        }
    }

    @Test
    void savesStateBeforeFirstChangeAndSkipsAdaptersWithoutServers() throws Exception {
        dns.beforeChange = () -> assertEquals(List.of(ETHERNET, WIFI), state.load().orElseThrow());
        open().engage();

        assertEquals(List.of("zmiana eth", "zmiana wifi", "czyszczenie"), dns.operations);
        assertEquals(List.of("::1"), dns.adapters.get("wifi").manualV6());
        assertEquals(VIRTUAL, dns.adapters.get("virt"));
    }

    @Test
    void restoresManualAndAutomaticSettings() throws Exception {
        open().engage();
        dns.operations.clear();

        assertTrue(switcher.restore());
        assertEquals(before, dns.adapters);
        assertTrue(state.load().isEmpty());
        assertEquals("czyszczenie", dns.operations.getLast());
    }

    @Test
    void secondRestoreDoesNothing() throws Exception {
        open().engage();
        switcher.restore();
        dns.operations.clear();

        assertFalse(switcher.restore());
        assertEquals(List.of(), dns.operations);
    }

    @Test
    void changesNothingWhenStateCannotBeSaved() throws Exception {
        Path file = Files.createFile(dir.resolve("file"));
        try (DnsSwitcher broken = DnsSwitcher.open(
                dns, new StateFile(file.resolve("state")), dir.resolve("other-lock"))) {
            assertThrows(IOException.class, broken::engage);
        }
        assertEquals(before, dns.adapters);
        assertEquals(List.of(), dns.operations);
    }

    @Test
    void undoesEverythingWhenOneAdapterFailsHalfway() throws Exception {
        dns.failingChange.add("wifi");

        IOException e = assertThrows(IOException.class, open()::engage);
        assertTrue(e.getMessage().contains("odmowa zmiany wifi"), e.getMessage());
        assertEquals(before, dns.adapters);
        assertTrue(state.load().isEmpty());
    }

    @Test
    void restoresOtherAdaptersAndRemembersFailedOne() throws Exception {
        open().engage();
        dns.failingRestore.add("eth");

        IOException e = assertThrows(IOException.class, switcher::restore);
        assertTrue(e.getMessage().contains("Ethernet"), e.getMessage());
        assertEquals(WIFI, dns.adapters.get("wifi"));
        assertEquals(List.of(ETHERNET), state.load().orElseThrow());

        dns.failingRestore.clear();
        assertTrue(switcher.restore());
        assertEquals(before, dns.adapters);
    }

    @Test
    void doesNotTrustSuccessWithoutChecking() throws Exception {
        open().engage();
        dns.ignoringRestore.add("wifi");

        assertThrows(IOException.class, switcher::restore);
        assertEquals(List.of(WIFI), state.load().orElseThrow());
    }

    @Test
    void restoresAdapterDisconnectedInTheMeantime() throws Exception {
        open().engage();
        dns.disconnected.add("wifi");

        switcher.restore();
        assertEquals(before, dns.adapters);
    }

    @Test
    void forgetsAdapterRemovedFromSystem() throws Exception {
        open().engage();
        dns.adapters.remove("wifi");

        assertTrue(switcher.restore());
        assertTrue(state.load().isEmpty());
    }

    @Test
    void respectsServersChangedByUserInTheMeantime() throws Exception {
        open().engage();
        dns.setManual("wifi", List.of("9.9.9.9"), List.of());

        switcher.restore();
        assertEquals(List.of("9.9.9.9"), dns.adapters.get("wifi").manualV4());
        assertEquals(ETHERNET, dns.adapters.get("eth"));
        assertTrue(state.load().isEmpty());
    }

    @Test
    void neverSavesLoopbackAsOriginalSetting() throws Exception {
        dns.setManual("wifi", List.of("127.0.0.1"), List.of()); // np. ktoś usunął plik stanu po awarii

        IOException e = assertThrows(IOException.class, open()::engage);
        assertTrue(e.getMessage().contains("Wi-Fi"), e.getMessage());
        assertTrue(state.load().isEmpty());
        assertEquals(List.of(), dns.operations);
    }

    @Test
    void neverOverwritesUnfinishedState() throws Exception {
        open();
        state.save(List.of(WIFI));

        assertThrows(IllegalStateException.class, switcher::engage);
        assertEquals(List.of(WIFI), state.load().orElseThrow());
    }

    @Test
    void refusesWhenNoAdapterHasServer() throws Exception {
        dns.disconnected.addAll(List.of("eth", "wifi"));

        assertThrows(IOException.class, open()::engage);
        assertEquals(List.of(), dns.operations);
    }

    @Test
    void failedCacheFlushDoesNotBreakSwitching() throws Exception {
        dns.failingFlush = true;

        assertDoesNotThrow(open()::engage);
        assertTrue(switcher.restore());
        assertEquals(before, dns.adapters);
    }

    @Test
    void closeRestoresAndBlocksLaterChange() throws Exception {
        open().engage();
        switcher.close();
        assertEquals(before, dns.adapters);

        // Ctrl+C podczas startu: główny wątek nie może zmienić DNS już po sprzątaniu.
        assertThrows(IllegalStateException.class, switcher::engage);
        assertEquals(before, dns.adapters);
    }

    @Test
    void closeWaitsForChangeInProgress() throws Exception {
        CountDownLatch changing = new CountDownLatch(1);
        dns.beforeChange = () -> {
            changing.countDown();
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        };
        open();
        Thread starting = Thread.ofPlatform().start(() -> assertDoesNotThrow(switcher::engage));
        assertTrue(changing.await(5, TimeUnit.SECONDS));

        switcher.close();
        starting.join();
        assertEquals(before, dns.adapters);
    }

    @Test
    void secondInstanceIsRefusedAndChangesNothing() throws Exception {
        open().engage();
        dns.operations.clear();

        IOException e = assertThrows(IOException.class, () -> DnsSwitcher.open(dns, state, dir.resolve("lock")));
        assertTrue(e.getMessage().contains("już działa"), e.getMessage());
        assertEquals(List.of(), dns.operations);

        switcher.close();
        open(); // po zamknięciu pierwszego można uruchomić następny
    }

    @Test
    void recoversAfterKilledProcess() throws Exception {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), LockHolder.class.getName(), dir.toString())
                .redirectErrorStream(true).start();
        try {
            assertEquals("gotowe", process.inputReader().readLine());
            assertThrows(IOException.class, this::open);
        } finally {
            process.destroyForcibly().waitFor();
        }
        dns.setManual("wifi", List.of("127.0.0.1"), List.of("::1")); // tak zostawił to zabity proces

        assertTrue(open().restore());
        assertEquals(before, dns.adapters);
    }

    @Test
    void finishesRestoreInterruptedAfterReset() throws Exception {
        open().engage();
        dns.interruptedRestore.add("eth");
        assertThrows(IOException.class, switcher::restore);
        assertEquals(List.of(), dns.adapters.get("eth").manualV4());

        dns.interruptedRestore.clear();
        assertTrue(switcher.restore());
        assertEquals(before, dns.adapters);
    }

    @Test
    void keepsIpv4ChangedByUserWhenIpv6StillPointsToBlocker() throws Exception {
        open().engage();
        dns.setManual("eth", List.of("9.9.9.9"), List.of("::1"));

        switcher.restore();
        assertEquals(List.of("9.9.9.9"), dns.adapters.get("eth").manualV4());
        assertEquals(List.of(), dns.adapters.get("eth").manualV6());
    }

    @Test
    void remembersUserServersWhenTheirRestoreIsInterrupted() throws Exception {
        open().engage();
        dns.setManual("eth", List.of("9.9.9.9"), List.of("::1"));
        dns.interruptedRestore.add("eth");
        assertThrows(IOException.class, switcher::restore);

        dns.interruptedRestore.clear();
        switcher.restore();
        assertEquals(List.of("9.9.9.9"), dns.adapters.get("eth").manualV4());
    }

    /** Przerwane polecenie może się jeszcze wykonać, więc odczyt „bez zmian” niczego nie dowodzi. */
    @Test
    void rollbackRestoresEvenAdapterThatLooksUntouched() throws Exception {
        dns.unclearChange.add("wifi");

        assertThrows(IOException.class, open()::engage);
        assertTrue(dns.operations.contains("przywrócenie wifi"), dns.operations.toString());
    }

    @Test
    void undoesChangesAfterUnexpectedException() throws Exception {
        int[] calls = {0};
        dns.beforeChange = () -> {
            if (++calls[0] == 2) {
                throw new IllegalStateException("błąd w programie");
            }
        };
        assertThrows(IllegalStateException.class, open()::engage);
        assertEquals(before, dns.adapters);
    }

    @Test
    void unexpectedExceptionDoesNotStopRestoringOtherAdapters() throws Exception {
        open().engage();
        int[] calls = {0};
        dns.beforeRestore = () -> {
            if (++calls[0] == 1) {
                throw new IllegalStateException("błąd w programie");
            }
        };
        assertThrows(IOException.class, switcher::restore);
        assertEquals(WIFI, dns.adapters.get("wifi"));
        assertEquals(List.of(ETHERNET), state.load().orElseThrow());
    }
}
