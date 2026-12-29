package dnsblocker.blocklist;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Pobiera listę domen i trzyma jej kopię na dysku na wypadek braku sieci. */
public final class BlocklistLoader {
    /** Mniej domen oznacza raczej stronę logowania albo ucięty plik niż prawdziwą listę. */
    private static final int MIN_DOMAINS = 1000;
    private static final Duration COPY_IS_FRESH = Duration.ofHours(24);

    private final HttpClient client;
    private final Path dataDir;
    private final Duration downloadLimit;

    public BlocklistLoader(HttpClient client, Path dataDir) {
        this(client, dataDir, Duration.ofSeconds(60));
    }

    BlocklistLoader(HttpClient client, Path dataDir, Duration downloadLimit) {
        this.client = client;
        this.dataDir = dataDir;
        this.downloadLimit = downloadLimit;
    }

    /** Brak pliku wyjątków jest w porządku; brak jakiejkolwiek listy kończy się wyjątkiem. */
    public Blocklist load(URI source, Path allowFile) throws IOException {
        Set<String> allowed = Files.exists(allowFile) ? readAllowFile(allowFile) : Set.of();
        return new Blocklist(new HashDomainSet(loadBlocked(source)), new HashDomainSet(allowed));
    }

    /** Ten plik pisze człowiek, więc o każdej niezrozumiałej linii mówimy, zamiast ją po cichu pominąć. */
    private static Set<String> readAllowFile(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        Set<String> allowed = new HashSet<>();
        for (String line : new String(content, encodingOf(content)).lines().toList()) {
            Set<String> domains = BlocklistParser.parse(new BufferedReader(new StringReader(line)));
            String text = line.replace("\uFEFF", "").strip();
            if (domains.isEmpty() && !text.isEmpty() && !text.startsWith("#")) {
                System.err.println("Pomijam linię w " + file.getFileName() + ", bo to nie jest sama domena: " + text);
            }
            allowed.addAll(domains);
        }
        return allowed;
    }

    /** Przekierowanie {@code >} w Windows PowerShell 5.1 zapisuje zwykle UTF-16 ze znacznikiem na początku. */
    private static Charset encodingOf(byte[] content) {
        if (content.length >= 2 && content[0] == (byte) 0xFF && content[1] == (byte) 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (content.length >= 2 && content[0] == (byte) 0xFE && content[1] == (byte) 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        return StandardCharsets.UTF_8;
    }

    private Set<String> loadBlocked(URI source) throws IOException {
        // Każdy adres ma własną kopię, żeby zmiana listy nie podsunęła domen z poprzedniej.
        Path copy = dataDir.resolve("blocklist-" + Integer.toHexString(source.toString().hashCode()) + ".txt");
        Set<String> saved = Files.exists(copy) ? readDomains(Files.newInputStream(copy)) : Set.of();
        boolean usable = saved.size() >= MIN_DOMAINS;
        if (usable && Files.getLastModifiedTime(copy).toInstant().isAfter(Instant.now().minus(COPY_IS_FRESH))) {
            return saved;
        }
        try {
            return download(source, copy);
        } catch (IOException e) {
            String problem = "Nie udało się pobrać listy " + source + ": " + e.getMessage();
            if (!usable) {
                throw new IOException(problem, e);
            }
            System.err.println(problem + ". Używam poprzedniej kopii.");
            return saved;
        }
    }

    private Set<String> download(URI source, Path copy) throws IOException {
        HttpResponse<byte[]> response = fetch(source);
        if (response.statusCode() != 200) {
            throw new IOException("serwer odpowiedział kodem " + response.statusCode());
        }
        Set<String> domains = readDomains(new ByteArrayInputStream(response.body()));
        if (domains.size() < MIN_DOMAINS) {
            throw new IOException("plik zawiera tylko " + domains.size() + " domen, oczekiwano co najmniej " + MIN_DOMAINS);
        }
        // Podmiana gotowego pliku: przerwany zapis nie zniszczy poprzedniej kopii.
        Files.createDirectories(dataDir);
        Path temporary = Files.createTempFile(dataDir, "blocklist", ".tmp");
        try {
            Files.write(temporary, response.body());
            Files.move(temporary, copy, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return domains;
    }

    /** Limit obejmuje całe pobieranie, także serwer, który zaczął odpowiadać i zamilkł. */
    private HttpResponse<byte[]> fetch(URI source) throws IOException {
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(
                HttpRequest.newBuilder(source).build(), HttpResponse.BodyHandlers.ofByteArray());
        try {
            return pending.get(downloadLimit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IOException("przekroczono limit czasu", e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().toString(), e.getCause());
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("przerwano pobieranie", e);
        }
    }

    private static Set<String> readDomains(InputStream input) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            return BlocklistParser.parse(reader);
        }
    }
}
