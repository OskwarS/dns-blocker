package dnsblocker.windows;

import java.nio.file.Path;
import java.util.List;

/** Osobny proces, który przełącza (udawany) DNS i czeka, aż test go zabije. */
final class LockHolder {
    private LockHolder() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        FakeSystemDns dns = new FakeSystemDns(
                new AdapterDns("wifi", "Wi-Fi", List.of(), List.of(), List.of("172.20.10.1"), List.of()));
        DnsSwitcher switcher = DnsSwitcher.open(
                dns, new StateFile(dir.resolve("state")), dir.resolve("lock"));
        switcher.engage();
        System.out.println("gotowe");
        Thread.sleep(60_000);
        switcher.close();
    }
}
