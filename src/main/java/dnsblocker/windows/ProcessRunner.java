package dnsblocker.windows;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

public final class ProcessRunner implements CommandRunner {
    private final Duration limit;

    /** @param limit po tym czasie polecenie jest przerywane */
    public ProcessRunner(Duration limit) {
        this.limit = limit;
    }

    @Override
    public Result run(List<String> command) throws IOException {
        Process process = new ProcessBuilder(command).start();
        try {
            process.getOutputStream().close();
            // Oba wyjścia czytamy na bieżąco: pełny bufor zatrzymałby polecenie.
            CompletableFuture<String> output = readAsync(process.getInputStream());
            CompletableFuture<String> error = readAsync(process.getErrorStream());
            if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException("Polecenie " + command.getFirst() + " nie zakończyło się na czas");
            }
            return new Result(process.exitValue(), output.join(), error.join());
        } catch (CompletionException e) {
            throw new IOException("Nie udało się odczytać wyniku polecenia " + command.getFirst(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Przerwano polecenie " + command.getFirst(), e);
        } finally {
            process.destroyForcibly();
        }
    }

    private static CompletableFuture<String> readAsync(InputStream stream) {
        CompletableFuture<String> result = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try (stream) {
                result.complete(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                result.completeExceptionally(new UncheckedIOException(e));
            }
        });
        return result;
    }
}
