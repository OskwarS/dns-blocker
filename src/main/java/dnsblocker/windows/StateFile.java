package dnsblocker.windows;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * Pierwotne ustawienia DNS zapisane na dysku. Istnienie pliku oznacza,
 * że są karty, których ustawienia trzeba jeszcze przywrócić.
 */
public final class StateFile {
    private static final String FORMAT = "1";

    private final Path path;

    public StateFile(Path path) {
        this.path = path.toAbsolutePath();
    }

    /** Po powrocie z tej metody dane są na dysku, a nie tylko w pamięci systemu. */
    public void save(List<AdapterDns> adapters) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("format", FORMAT);
        properties.setProperty("count", Integer.toString(adapters.size()));
        for (int i = 0; i < adapters.size(); i++) {
            AdapterDns adapter = adapters.get(i);
            String prefix = "adapter." + i + ".";
            properties.setProperty(prefix + "id", adapter.id());
            properties.setProperty(prefix + "name", adapter.name());
            properties.setProperty(prefix + "manualV4", String.join(",", adapter.manualV4()));
            properties.setProperty(prefix + "manualV6", String.join(",", adapter.manualV6()));
            properties.setProperty(prefix + "effectiveV4", String.join(",", adapter.effectiveV4()));
            properties.setProperty(prefix + "effectiveV6", String.join(",", adapter.effectiveV6()));
        }
        StringWriter text = new StringWriter();
        properties.store(text, "DNS sprzed uruchomienia blokera. Nie usuwaj; przywraca go polecenie restore.");

        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(text.toString());
            while (bytes.hasRemaining()) {
                file.write(bytes);
            }
            file.force(true); // zanik prądu tuż po zmianie DNS nie może zabrać tego zapisu
        }
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Pusty wynik oznacza, że nie ma czego przywracać. */
    public Optional<List<AdapterDns>> load() throws IOException {
        if (!Files.exists(path)) {
            return Optional.empty();
        }
        try (Reader reader = Files.newBufferedReader(path)) {
            Properties properties = new Properties();
            properties.load(reader);
            if (!FORMAT.equals(properties.getProperty("format"))) {
                throw new IllegalArgumentException("nieznany format");
            }
            int count = Integer.parseInt(required(properties, "count"));
            List<AdapterDns> adapters = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String prefix = "adapter." + i + ".";
                adapters.add(new AdapterDns(
                        required(properties, prefix + "id"),
                        required(properties, prefix + "name"),
                        servers(properties, prefix + "manualV4"),
                        servers(properties, prefix + "manualV6"),
                        servers(properties, prefix + "effectiveV4"),
                        servers(properties, prefix + "effectiveV6")));
            }
            return Optional.of(List.copyOf(adapters));
        } catch (IllegalArgumentException e) {
            throw new IOException("Plik ze starymi ustawieniami DNS jest uszkodzony: " + path
                    + " (" + e.getMessage() + "). Ustaw DNS ręcznie według README, a potem usuń ten plik.", e);
        }
    }

    public void delete() throws IOException {
        Files.deleteIfExists(path);
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("brak pola " + key);
        }
        return value;
    }

    private static List<String> servers(Properties properties, String key) {
        String value = required(properties, key);
        return value.isEmpty() ? List.of() : List.of(value.split(","));
    }
}
