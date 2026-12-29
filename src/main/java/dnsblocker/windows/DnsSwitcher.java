package dnsblocker.windows;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Kieruje DNS systemu na bloker i przywraca poprzednie ustawienia.
 *
 * <p>Zasada: najpierw zapis starych ustawień na dysk, potem zmiana. Dzięki temu w każdej chwili,
 * także po zabiciu procesu, na dysku jest wszystko, czego trzeba do przywrócenia.
 *
 * <p>Metody są synchronized, bo Ctrl+C uruchamia sprzątanie w osobnym wątku, czasem w trakcie startu.
 */
public final class DnsSwitcher implements AutoCloseable {
    private final SystemDns dns;
    private final StateFile state;
    private final FileChannel lockChannel;
    private boolean closed;

    private DnsSwitcher(SystemDns dns, StateFile state, FileChannel lockChannel) {
        this.dns = dns;
        this.state = state;
        this.lockChannel = lockChannel;
    }

    /**
     * Zajmuje blokadę pliku, więc naraz działa tylko jeden bloker. System zwalnia ją sam,
     * gdy proces się kończy, nawet zabity, dlatego nie zostaje po awarii.
     */
    public static DnsSwitcher open(SystemDns dns, StateFile state, Path lockFile) throws IOException {
        Files.createDirectories(lockFile.toAbsolutePath().getParent());
        FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock = null;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            // Blokadę ma ten sam proces; traktujemy to tak samo jak inny.
        } finally {
            if (lock == null) {
                channel.close();
            }
        }
        if (lock == null) {
            throw new IOException("Bloker już działa. Zakończ go klawiszami Ctrl+C w jego oknie.");
        }
        return new DnsSwitcher(dns, state, channel);
    }

    /** Kieruje na bloker wszystkie aktywne karty albo żadną. */
    public synchronized void engage() throws IOException {
        if (closed) {
            throw new IllegalStateException("Bloker jest już zamykany");
        }
        if (state.load().isPresent()) {
            throw new IllegalStateException("Najpierw trzeba przywrócić ustawienia z poprzedniego uruchomienia");
        }
        List<AdapterDns> adapters = dns.activeAdapters().stream().filter(AdapterDns::hasRealServer).toList();
        if (adapters.isEmpty()) {
            throw new IOException("Żadna podłączona karta sieciowa nie ma serwera DNS. Sprawdź połączenie z internetem.");
        }
        for (AdapterDns adapter : adapters) {
            if (adapter.pointsToLoopback()) {
                throw new IOException("Karta " + adapter.name() + " już używa DNS na tym komputerze,"
                        + " a nie wiadomo, co było wcześniej. Przywróć jej DNS według README.");
            }
        }

        state.save(adapters);
        try {
            for (AdapterDns adapter : adapters) {
                dns.useLoopback(adapter);
            }
        } catch (IOException e) {
            try {
                restore();
            } catch (IOException restoreFailure) {
                e.addSuppressed(restoreFailure);
            }
            throw e;
        }
        flushCache();
    }

    /**
     * Przywraca ustawienia z pliku, także pozostawione przez zabity proces.
     *
     * @return false, gdy nie było czego przywracać
     * @throws IOException gdy choć jedna karta się nie udała; plik pamięta wtedy tylko te nieudane
     */
    public synchronized boolean restore() throws IOException {
        Optional<List<AdapterDns>> saved = state.load();
        if (saved.isEmpty()) {
            return false;
        }
        List<AdapterDns> failed = new ArrayList<>();
        List<IOException> causes = new ArrayList<>();
        for (AdapterDns original : saved.get()) {
            try {
                restoreAdapter(original);
            } catch (IOException e) {
                failed.add(original);
                causes.add(e);
            }
        }
        flushCache();
        if (failed.isEmpty()) {
            state.delete();
            return true;
        }
        state.save(failed);
        String names = String.join(", ", failed.stream().map(AdapterDns::name).toList());
        IOException summary = new IOException("Nie udało się przywrócić DNS kart: " + names
                + ". Uruchom polecenie restore albo ustaw DNS według README.");
        causes.forEach(summary::addSuppressed);
        throw summary;
    }

    private void restoreAdapter(AdapterDns original) throws IOException {
        Optional<AdapterDns> current = dns.find(original.id());
        // Karta usunięta z systemu albo DNS zmieniony przez użytkownika: nie ma tu już nic naszego.
        if (current.isEmpty() || !current.get().pointsToLoopback()) {
            return;
        }
        dns.restore(original);
        Optional<AdapterDns> after = dns.find(original.id());
        if (after.isPresent() && !after.get().hasSameManualServers(original)) {
            throw new IOException("Karta " + original.name() + " ma nadal inne ustawienia, choć system zgłosił sukces");
        }
    }

    /** Bez wyczyszczenia stare odpowiedzi znikną same po czasie TTL, więc to nie powód do przerwania. */
    private void flushCache() {
        try {
            dns.flushCache();
        } catch (IOException e) {
            System.err.println("Nie udało się wyczyścić pamięci DNS systemu: " + e.getMessage());
        }
    }

    /** Przywraca ustawienia i zwalnia blokadę. Późniejsze {@link #engage()} już niczego nie zmieni. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            restore();
        } finally {
            lockChannel.close();
        }
    }
}
