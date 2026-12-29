package dnsblocker.windows;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Sprawdza, który program zajmuje port. */
public final class PortOwner {
    private final CommandRunner runner;

    public PortOwner(CommandRunner runner) {
        this.runner = runner;
    }

    /** Nazwa i numer procesu, który nasłuchuje na porcie UDP lub TCP. */
    public Optional<String> find(int port) throws IOException {
        String netstat = System.getenv("SystemRoot") + "\\System32\\netstat.exe";
        for (String line : runner.run(List.of(netstat, "-ano")).output().lines().toList()) {
            // UDP: protokół, adres, adres zdalny, PID. TCP ma przed PID jeszcze stan połączenia.
            String[] words = line.strip().split("\\s+");
            boolean listening = words.length == 4 && words[0].equals("UDP")
                    || words.length == 5 && words[0].equals("TCP") && words[2].endsWith(":0");
            if (listening && words[1].endsWith(":" + port)) {
                return Optional.of(describe(words[words.length - 1]));
            }
        }
        return Optional.empty();
    }

    private static String describe(String pid) {
        return ProcessHandle.of(Long.parseLong(pid))
                .flatMap(process -> process.info().command())
                .map(path -> path.substring(path.lastIndexOf('\\') + 1) + " (PID " + pid + ")")
                .orElse("PID " + pid);
    }
}
