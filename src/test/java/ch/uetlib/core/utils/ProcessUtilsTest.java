package ch.uetlib.core.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.uetlib.core.process.ProcessConfig;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

@DisabledOnOs(OS.WINDOWS)
class ProcessUtilsTest {

    @Test
    void finishedProcessReturnsItsOutput() throws IOException {
        final var result = ProcessUtils.executeProcess(List.of("echo", "hello"));

        assertTrue(result.didFinish());
        assertTrue(result.success());
        assertEquals(List.of("hello"), result.stdout());
    }

    @Test
    void processExceedingTheSubSecondTimeoutIsTerminatedPromptly() throws IOException {
        final var config =
                ProcessConfig.builder()
                        .command(List.of("sh", "-c", "echo $$; echo before-timeout; sleep 30"))
                        .timeout(Duration.ofMillis(200))
                        .build();

        final var startNanos = System.nanoTime();
        final var result = ProcessUtils.executeProcess(config);
        final var elapsed = Duration.ofNanos(System.nanoTime() - startNanos);

        assertFalse(result.didFinish());
        assertTrue(
                elapsed.compareTo(Duration.ofSeconds(5)) < 0,
                "Expected timeout to return promptly, but took " + elapsed);
        assertTrue(result.stdout().contains("before-timeout"));
        final var pid = Long.parseLong(result.stdout().getFirst());
        assertFalse(
                ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false),
                "Timed-out process " + pid + " should have been terminated");
    }

    @Test
    void processWritingLargeStdoutAndStderrDoesNotDeadlock() throws IOException {
        final var config =
                ProcessConfig.builder()
                        .command(
                                List.of(
                                        "sh",
                                        "-c",
                                        "i=0; while [ $i -lt 4000 ]; do "
                                                + "echo \"stdout-line-$i-012345678901234567890123456789\"; "
                                                + "echo \"stderr-line-$i-012345678901234567890123456789\" >&2; "
                                                + "i=$((i+1)); done"))
                        .timeout(Duration.ofSeconds(10))
                        .build();

        final var result = ProcessUtils.executeProcess(config);

        assertTrue(result.didFinish());
        assertTrue(result.success());
        assertEquals(4000, result.stdout().size());
        assertEquals(4000, result.stderr().size());
    }
}
