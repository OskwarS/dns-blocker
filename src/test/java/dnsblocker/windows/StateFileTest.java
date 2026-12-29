package dnsblocker.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StateFileTest {
    private static final AdapterDns MANUAL = new AdapterDns("{guid-1}", "Połączenie 'lokalne' = 1\\#",
            List.of("192.168.1.1", "192.168.68.1"), List.of(), List.of("192.168.1.1", "192.168.68.1"),
            List.of("fe80::1%12"));
    private static final AdapterDns AUTOMATIC = new AdapterDns("{guid-2}", "Wi-Fi",
            List.of(), List.of(), List.of("172.20.10.1"), List.of());

    @TempDir
    Path dir;
    private Path path;
    private StateFile state;

    @BeforeEach
    void setUp() {
        path = dir.resolve("data").resolve("dns-state.properties"); // folder jeszcze nie istnieje
        state = new StateFile(path);
    }

    @Test
    void returnsExactlyWhatWasSaved() throws Exception {
        assertEquals(Optional.empty(), state.load());

        state.save(List.of(MANUAL, AUTOMATIC));
        assertEquals(Optional.of(List.of(MANUAL, AUTOMATIC)), new StateFile(path).load());

        state.save(List.of(AUTOMATIC));
        assertEquals(Optional.of(List.of(AUTOMATIC)), state.load());
        try (var files = Files.list(path.getParent())) {
            assertEquals(1, files.count()); // bez pozostawionych plików tymczasowych
        }
    }

    @Test
    void deletesFileAndToleratesMissingOne() throws Exception {
        state.save(List.of(MANUAL));
        state.delete();
        state.delete();

        assertFalse(Files.exists(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "format=1\n",
            "format=1\ncount=abc\n",
            "format=1\ncount=1\nadapter.0.id={guid}\n",
            "format=2\ncount=0\n",
            "format=1\ncount=1\n\\u00zz=1\n"
    })
    void explainsWhatToDoWithDamagedFile(String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);

        IOException e = assertThrows(IOException.class, state::load);
        assertTrue(e.getMessage().contains(path.toString()), e.getMessage());
        assertTrue(e.getMessage().contains("uszkodzony"), e.getMessage());
        assertTrue(Files.exists(path));
    }

    @Test
    void comparesAddressesByValueNotByText() {
        AdapterDns upperCase = new AdapterDns("a", "a", List.of(), List.of("2001:DB8:0::1"), List.of(), List.of());
        AdapterDns shortened = new AdapterDns("a", "a", List.of(), List.of("2001:db8::1"), List.of(), List.of());

        assertTrue(upperCase.hasSameManualServers(shortened));
        assertFalse(upperCase.hasSameManualServers(AUTOMATIC));
    }
}
