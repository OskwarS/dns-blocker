package dnsblocker.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Uruchamia prawdziwe polecenia, ale tylko takie, które niczego nie zmieniają. */
class ProcessRunnerTest {
    private final ProcessRunner runner = new ProcessRunner(Duration.ofSeconds(10));

    @Test
    void returnsOutputErrorAndExitCode() throws Exception {
        CommandRunner.Result result = runner.run(List.of("cmd.exe", "/c", "echo wynik& echo problem>&2& exit 3"));

        assertEquals(3, result.exitCode());
        assertEquals("wynik", result.output().strip());
        assertEquals("problem", result.error().strip());
    }

    @Test
    void stopsCommandThatHangs() {
        long start = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> new ProcessRunner(Duration.ofMillis(300))
                .run(List.of("ping.exe", "-n", "30", "127.0.0.1")));

        assertTrue(e.getMessage().contains("ping.exe"), e.getMessage());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5);
    }

    @Test
    void findsProcessUsingPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            String owner = new PortOwner(runner).find(socket.getLocalPort()).orElseThrow();

            assertTrue(owner.contains("java.exe"), owner);
            assertTrue(owner.contains(Long.toString(ProcessHandle.current().pid())), owner);
        }
    }

    @Test
    void matchesWholePortNumber() throws Exception {
        PortOwner owner = new PortOwner(command -> new CommandRunner.Result(0, """
                  Proto  Local Address          Foreign Address        State           PID
                  TCP    127.0.0.1:5353         0.0.0.0:0              LISTENING       999999991
                  TCP    127.0.0.1:50000        10.0.0.1:53            ESTABLISHED     999999992
                  UDP    [::1]:54               *:*                                    999999993
                """, ""));

        assertTrue(owner.find(53).isEmpty());
        assertEquals("PID 999999993", owner.find(54).orElseThrow());
    }
}
