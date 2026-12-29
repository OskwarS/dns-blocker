package dnsblocker.windows;

import java.io.IOException;
import java.util.List;

/** Uruchamia polecenia systemu. */
public interface CommandRunner {
    record Result(int exitCode, String output, String error) {
    }

    Result run(List<String> command) throws IOException;
}
