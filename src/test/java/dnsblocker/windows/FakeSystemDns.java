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
final class FakeSystemDns implements SystemDns {
    interface Hook {
        void run() throws IOException;
    }

    final Map<String, AdapterDns> adapters = new LinkedHashMap<>();
    final Set<String> disconnected = new HashSet<>();
    final Set<String> failingChange = new HashSet<>();
    final Set<String> failingRestore = new HashSet<>();
    /** Karty, dla których system zgłasza sukces, ale niczego nie zmienia. */
    final Set<String> ignoringRestore = new HashSet<>();
    final List<String> operations = new ArrayList<>();
    boolean failingFlush;
    Hook beforeChange = () -> { };

    FakeSystemDns(AdapterDns... adapters) {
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
        // Awaria w połowie: IPv4 już zmienione, IPv6 jeszcze nie.
        setManual(adapter.id(), List.of("127.0.0.1"), adapter.manualV6());
        if (failingChange.contains(adapter.id())) {
            throw new IOException("odmowa zmiany " + adapter.id());
        }
        setManual(adapter.id(), List.of("127.0.0.1"), List.of("::1"));
    }

    @Override
    public void restore(AdapterDns original) throws IOException {
        operations.add("przywrócenie " + original.id());
        if (failingRestore.contains(original.id())) {
            throw new IOException("odmowa przywrócenia " + original.id());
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

    void setManual(String id, List<String> v4, List<String> v6) {
        AdapterDns old = adapters.get(id);
        adapters.put(id, new AdapterDns(id, old.name(), v4, v6, old.effectiveV4(), old.effectiveV6()));
    }
}
