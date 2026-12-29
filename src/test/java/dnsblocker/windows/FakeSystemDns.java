package dnsblocker.windows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Udaje Windows: pamięta ustawienia kart i psuje się na życzenie. */
public final class FakeSystemDns implements SystemDns {
    public interface Hook {
        void run() throws IOException;
    }

    public final Map<String, AdapterDns> adapters = new LinkedHashMap<>();
    public final Set<String> disconnected = new HashSet<>();
    public final Set<String> failingChange = new HashSet<>();
    public final Set<String> failingRestore = new HashSet<>();
    /** Karty, których przywracanie urywa się po przejściu na tryb automatyczny. */
    public final Set<String> interruptedRestore = new HashSet<>();
    /** Karty, których zmiana zgłasza błąd, zanim widać jej skutek. */
    public final Set<String> unclearChange = new HashSet<>();
    /** Karty, dla których system zgłasza sukces, ale niczego nie zmienia. */
    public final Set<String> ignoringRestore = new HashSet<>();
    public final List<String> operations = new ArrayList<>();
    public boolean failingFlush;
    public Hook beforeChange = () -> { };
    public Hook beforeRestore = () -> { };

    public FakeSystemDns(AdapterDns... adapters) {
        for (AdapterDns adapter : adapters) {
            this.adapters.put(adapter.id(), adapter);
        }
    }

    @Override
    public List<AdapterDns> activeAdapters() {
        return adapters.values().stream().filter(adapter -> !disconnected.contains(adapter.id())).toList();
    }

    @Override
    public Optional<AdapterDns> find(String id) {
        return Optional.ofNullable(adapters.get(id));
    }

    @Override
    public void useLoopback(AdapterDns adapter) throws IOException {
        beforeChange.run();
        operations.add("zmiana " + adapter.id());
        if (unclearChange.contains(adapter.id())) {
            throw new IOException("przekroczono czas " + adapter.id());
        }
        // Awaria w połowie: IPv4 już zmienione, IPv6 jeszcze nie.
        setManual(adapter.id(), List.of("127.0.0.1"), adapter.manualV6());
        if (failingChange.contains(adapter.id())) {
            throw new IOException("odmowa zmiany " + adapter.id());
        }
        setManual(adapter.id(), List.of("127.0.0.1"), List.of("::1"));
    }

    @Override
    public void restore(AdapterDns original) throws IOException {
        beforeRestore.run();
        operations.add("przywrócenie " + original.id());
        if (failingRestore.contains(original.id())) {
            throw new IOException("odmowa przywrócenia " + original.id());
        }
        if (interruptedRestore.contains(original.id())) {
            setManual(original.id(), List.of(), List.of());
            throw new IOException("przerwane przywracanie " + original.id());
        }
        if (!ignoringRestore.contains(original.id())) {
            setManual(original.id(), original.manualV4(), original.manualV6());
        }
    }

    @Override
    public void flushCache() throws IOException {
        operations.add("czyszczenie");
        if (failingFlush) {
            throw new IOException("odmowa czyszczenia");
        }
    }

    public void setManual(String id, List<String> v4, List<String> v6) {
        AdapterDns old = adapters.get(id);
        adapters.put(id, new AdapterDns(id, old.name(), v4, v6, old.effectiveV4(), old.effectiveV6()));
    }
}
