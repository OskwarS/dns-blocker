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
        } catch (IOException | RuntimeException e) {
            try {
                restoreSaved(true);
            } catch (IOException | RuntimeException restoreFailure) {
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
        return restoreSaved(false);
    }

    /**
     * @param afterFailedChange przywraca wszystko bez patrzenia na bieżące ustawienia: polecenie przerwane
     *                          limitem czasu może się jeszcze wykonać, więc odczyt „bez zmian” niczego nie dowodzi
     */
    private boolean restoreSaved(boolean afterFailedChange) throws IOException {
        Optional<List<AdapterDns>> saved = state.load();
        if (saved.isEmpty()) {
            return false;
        }
        List<AdapterDns> remaining = new ArrayList<>(saved.get());
        List<Exception> causes = new ArrayList<>();
        for (AdapterDns original : saved.get()) {
            int index = remaining.indexOf(original);
            try {
                AdapterDns target = afterFailedChange ? original : keepUserChanges(original);
                if (!target.equals(original)) {
                    // Zanim cokolwiek ruszymy, zapisujemy też serwery wpisane w trakcie przez użytkownika.
                    remaining.set(index, target);
                    state.save(remaining);
                }
                restoreAdapter(target, afterFailedChange);
                remaining.remove(index);
            } catch (IOException | RuntimeException e) {
                causes.add(e); // błąd jednej karty nie może zatrzymać pozostałych
            }
        }
        flushCache();
        if (remaining.isEmpty()) {
            state.delete();
            return true;
        }
        state.save(remaining);
        String names = String.join(", ", remaining.stream().map(AdapterDns::name).toList());
        IOException summary = new IOException("Nie udało się przywrócić DNS kart: " + names
                + ". Uruchom polecenie restore albo ustaw DNS według README.");
        causes.forEach(summary::addSuppressed);
        throw summary;
    }

    /** Ustawienia do przywrócenia: zapisane, ale z serwerami, które użytkownik zmienił w trakcie. */
    private AdapterDns keepUserChanges(AdapterDns original) throws IOException {
        Optional<AdapterDns> current = dns.find(original.id());
        if (current.isEmpty()) {
            return original;
        }
        return new AdapterDns(original.id(), original.name(),
                chosenByUser(current.get().manualV4()) ? current.get().manualV4() : original.manualV4(),
                chosenByUser(current.get().manualV6()) ? current.get().manualV6() : original.manualV6(),
                original.effectiveV4(), original.effectiveV6());
    }

    /**
     * Pusta lista to nie wybór użytkownika: tak samo wygląda przywracanie przerwane w połowie,
     * po przejściu na tryb automatyczny, a przed wpisaniem serwerów.
     */
    private static boolean chosenByUser(List<String> servers) {
        return !servers.isEmpty() && servers.stream().noneMatch(AdapterDns::isLoopback);
    }

    private void restoreAdapter(AdapterDns target, boolean evenIfUnchanged) throws IOException {
        Optional<AdapterDns> current = dns.find(target.id());
        if (current.isEmpty()) {
            return; // karta usunięta z systemu
        }
        if (!evenIfUnchanged && current.get().hasSameManualServers(target)) {
            return;
        }
        dns.restore(target);
        Optional<AdapterDns> after = dns.find(target.id());
        if (after.isPresent() && !after.get().hasSameManualServers(target)) {
            throw new IOException("Karta " + target.name() + " ma nadal inne ustawienia, choć system zgłosił sukces");
        }
    }

    /** Bez wyczyszczenia stare odpowiedzi znikną same po czasie TTL, więc to nie powód do przerwania. */
    private void flushCache() {
        try {
            dns.flushCache();
        } catch (IOException | RuntimeException e) {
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
