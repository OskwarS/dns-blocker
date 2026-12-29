package dnsblocker;

import dnsblocker.windows.AdapterDns;
import dnsblocker.windows.PortOwner;
import dnsblocker.windows.StateFile;
import dnsblocker.windows.SystemDns;
import java.io.IOException;
import java.util.List;

/** Polecenie check: opisuje stan komputera i niczego nie zmienia. */
final class SystemCheck {
    private static final int DNS_PORT = 53;

    private SystemCheck() {
    }

    static String describe(SystemDns dns, PortOwner owner, StateFile state, boolean administrator) throws IOException {
        StringBuilder text = new StringBuilder();
        text.append("Uprawnienia administratora: ").append(administrator ? "tak" : "nie").append('\n');
        text.append("Port 53: ").append(owner.find(DNS_PORT).map(name -> "zajmuje go " + name).orElse("wolny"))
                .append('\n');
        text.append("Zapisane ustawienia do przywrócenia: ")
                .append(state.load().map(SystemCheck::names).orElse("brak")).append('\n');
        text.append("Karty sieciowe:\n");
        for (AdapterDns adapter : dns.activeAdapters()) {
            text.append("  ").append(adapter.name()).append(": ").append(describe(adapter)).append('\n');
        }
        return text.toString();
    }

    private static String names(List<AdapterDns> adapters) {
        return String.join(", ", adapters.stream().map(AdapterDns::name).toList());
    }

    private static String describe(AdapterDns adapter) {
        if (adapter.pointsToLoopback()) {
            return "używa DNS na tym komputerze";
        }
        if (!adapter.hasRealServer()) {
            return "bez serwera DNS, zostanie pominięta";
        }
        boolean automatic = adapter.manualV4().isEmpty() && adapter.manualV6().isEmpty();
        return (automatic ? "automatycznie, " : "ręcznie, ") + String.join(", ", adapter.realServers());
    }
}
