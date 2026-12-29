package dnsblocker.upstream;

import static dnsblocker.testing.Packets.A_IN;
import static dnsblocker.testing.Packets.EXAMPLE_COM;
import static dnsblocker.testing.Packets.bytes;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.protocol.DnsParser;
import dnsblocker.testing.FakeUpstream;
import dnsblocker.testing.FakeUpstream.Behavior;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NetworkUpstreamTest {
    private static final byte[] QUERY = bytes("1234 0100 0001 0000 0000 0000", EXAMPLE_COM, A_IN);

    @Test
    void returnsAnswerWithClientIdButAsksWithRandomOnes() throws Exception {
        try (FakeUpstream server = new FakeUpstream()) {
            for (int i = 0; i < 20; i++) {
                assertArrayEquals(FakeUpstream.answer(QUERY), ask(1000, server.address()));
            }
            assertTrue(new HashSet<>(server.receivedIds()).size() > 10, "identyfikatory: " + server.receivedIds());
        }
    }

    @ParameterizedTest
    @EnumSource(mode = EnumSource.Mode.MATCH_ANY, names = ".*_THEN_ANSWER")
    void ignoresForeignPacketAndWaitsForRealAnswer(Behavior behavior) throws Exception {
        try (FakeUpstream server = new FakeUpstream(behavior)) {
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(1000, server.address()));
            assertEquals(1, server.receivedIds().size());
        }
    }

    @Test
    void retriesOnceAfterSilence() throws Exception {
        try (FakeUpstream server = new FakeUpstream(Behavior.SILENT)) {
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(200, server.address()));
            assertEquals(2, server.receivedIds().size());
        }
    }

    @Test
    void secondAttemptGoesToNextServer() throws Exception {
        try (FakeUpstream silent = new FakeUpstream(Behavior.SILENT, Behavior.SILENT);
                FakeUpstream working = new FakeUpstream()) {
            assertArrayEquals(FakeUpstream.answer(QUERY), ask(200, silent.address(), working.address()));
            assertEquals(1, silent.receivedIds().size());
            assertEquals(1, working.receivedIds().size());
        }
    }

    @Test
    void failsAfterTwoSilentAttempts() throws Exception {
        try (FakeUpstream server = new FakeUpstream(Behavior.SILENT, Behavior.SILENT)) {
            assertThrows(IOException.class, () -> ask(100, server.address()));
            assertEquals(2, server.receivedIds().size());
        }
    }

    @Test
    void receivesUdpAnswerLargerThanClientLimit() throws Exception {
        try (FakeUpstream server = new FakeUpstream()) {
            server.recordsPerAnswer(61); // 1005 bajtów przy limicie klienta 512
            assertArrayEquals(FakeUpstream.answer(QUERY, 61), ask(1000, server.address()));
        }
    }

    @Test
    void asksOverTcp() throws Exception {
        try (FakeUpstream server = new FakeUpstream()) {
            server.recordsPerAnswer(4000); // 64 kB, więcej niż mieści jeden pakiet sieciowy
            assertArrayEquals(FakeUpstream.answer(QUERY, 4000), askTcp(2000, server.address()));
            assertEquals(1, server.tcpQueries());
            assertEquals(0, server.receivedIds().size());
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"SILENT", "WRONG_ID_THEN_ANSWER"})
    void retriesOverTcp(Behavior firstBehavior) throws Exception {
        try (FakeUpstream server = new FakeUpstream(firstBehavior)) {
            assertArrayEquals(FakeUpstream.answer(QUERY), askTcp(300, server.address()));
            assertEquals(2, server.tcpQueries());
        }
    }

    private static byte[] ask(int timeoutMillis, InetSocketAddress... servers) throws Exception {
        return ask(false, timeoutMillis, servers);
    }

    private static byte[] askTcp(int timeoutMillis, InetSocketAddress... servers) throws Exception {
        return ask(true, timeoutMillis, servers);
    }

    private static byte[] ask(boolean tcp, int timeoutMillis, InetSocketAddress... servers) throws Exception {
        return new NetworkUpstream(List.of(servers), Duration.ofMillis(timeoutMillis))
                .query(QUERY, DnsParser.parseQuery(QUERY), tcp);
    }

    @Test
    void triesEveryServerAndRemembersWorkingOne() throws Exception {
        try (FakeUpstream first = new FakeUpstream(Behavior.SILENT, Behavior.SILENT);
                FakeUpstream second = new FakeUpstream(Behavior.SILENT, Behavior.SILENT);
                FakeUpstream third = new FakeUpstream()) {
            NetworkUpstream upstream = new NetworkUpstream(
                    List.of(first.address(), second.address(), third.address()), Duration.ofMillis(300));
            for (int i = 0; i < 3; i++) {
                assertArrayEquals(FakeUpstream.answer(QUERY),
                        upstream.query(QUERY, DnsParser.parseQuery(QUERY), false));
            }
            assertEquals(1, first.receivedIds().size());
            assertEquals(1, second.receivedIds().size());
            assertEquals(3, third.receivedIds().size());
        }
    }
}
