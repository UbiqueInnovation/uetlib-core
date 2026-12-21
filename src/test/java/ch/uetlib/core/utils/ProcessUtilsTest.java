package ch.uetlib.core.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.uetlib.core.process.ProcessConfig;

import com.pivovarit.function.exception.WrappedException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@DisabledOnOs(OS.WINDOWS)
@Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ProcessUtilsTest {

    @Test
    void finishedProcessReturnsItsOutput() throws IOException {
        final var result = ProcessUtils.executeProcess(List.of("echo", "hello"));

        assertTrue(result.didFinish());
        assertTrue(result.success());
        assertEquals(List.of("hello"), result.stdout());
    }

    @Test
    void processExceedingTheTimeoutIsTerminatedPromptly() throws IOException {
        final var config =
                ProcessConfig.builder()
                        .command(List.of("sh", "-c", "echo $$; echo before-timeout; exec sleep 30"))
                        .timeout(Duration.ofSeconds(2))
                        .build();

        final var startNanos = System.nanoTime();
        final var result = ProcessUtils.executeProcess(config);
        final var elapsed = Duration.ofNanos(System.nanoTime() - startNanos);

        assertFalse(result.didFinish());
        assertTrue(
                elapsed.compareTo(Duration.ofSeconds(8)) < 0,
                "Expected timeout to return promptly, but took " + elapsed);
        assertTrue(result.stdout().contains("before-timeout"));
        assertTerminates(Long.parseLong(result.stdout().getFirst()));
    }

    @Test
    void descendantIgnoringGracefulTerminationIsTerminatedForcibly() throws IOException {
        // The parent exits on SIGTERM, while its child ignores it
        final var config =
                ProcessConfig.builder()
                        .command(
                                List.of(
                                        "sh",
                                        "-c",
                                        "sh -c 'trap \"\" TERM; echo $$; exec sleep 30' & wait"))
                        .timeout(Duration.ofSeconds(2))
                        .build();

        final var result = ProcessUtils.executeProcess(config);

        assertFalse(result.didFinish());
        assertTerminates(Long.parseLong(result.stdout().getFirst()));
    }

    @Test
    void finishedProcessWithBackgroundChildHoldingStdoutReturnsPromptly() throws IOException {
        final var config =
                ProcessConfig.builder()
                        .command(List.of("sh", "-c", "sleep 30 & echo $!; echo done"))
                        .build();

        final var startNanos = System.nanoTime();
        final var result = ProcessUtils.executeProcess(config);
        final var elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
        ProcessHandle.of(Long.parseLong(result.stdout().getFirst()))
                .ifPresent(ProcessHandle::destroyForcibly);

        assertTrue(result.success());
        assertEquals("done", result.stdout().getLast());
        assertTrue(
                elapsed.compareTo(Duration.ofSeconds(8)) < 0,
                "Expected to return promptly, but took " + elapsed);
    }

    @Test
    void interruptionTerminatesTheProcess(@TempDir final Path directory) throws Exception {
        final var pidFile = directory.resolve("pid");
        final var config =
                ProcessConfig.builder()
                        .command(List.of("sh", "-c", "echo $$ > tmp; mv tmp pid; exec sleep 30"))
                        .directory(directory)
                        .timeout(Duration.ofSeconds(30))
                        .build();
        final var thrown = new AtomicReference<Throwable>();
        final var interruptFlagRestored = new AtomicBoolean();
        final var caller =
                new Thread(() -> {
                    try {
                        ProcessUtils.executeProcess(config);
                    } catch (final Exception e) {
                        thrown.set(e);
                        interruptFlagRestored.set(Thread.currentThread().isInterrupted());
                    }
                });

        caller.start();
        while (!Files.exists(pidFile)) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        caller.interrupt();
        caller.join();

        assertInstanceOf(WrappedException.class, thrown.get());
        assertInstanceOf(InterruptedException.class, thrown.get().getCause());
        assertTrue(interruptFlagRestored.get());
        assertTerminates(Long.parseLong(Files.readString(pidFile).strip()));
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

    /** Fails if the process is still running after a few seconds. */
    private static void assertTerminates(final long pid) {
        ProcessHandle.of(pid)
                .ifPresent(process -> process.onExit().orTimeout(5, TimeUnit.SECONDS).join());
    }
}
