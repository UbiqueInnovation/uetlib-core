package ch.uetlib.core.utils;

import ch.uetlib.core.process.FinishedProcessResult;
import ch.uetlib.core.process.ProcessConfig;
import ch.uetlib.core.process.ProcessResult;
import ch.uetlib.core.process.UnfinishedProcessResult;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.pivovarit.function.exception.WrappedException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class ProcessUtils {

    private static final Logger logger = LoggerFactory.getLogger(ProcessUtils.class);
    private static final Duration GRACEFUL_TERMINATION_TIMEOUT = Duration.ofMillis(200);
    private static final Duration FORCIBLE_TERMINATION_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration STREAM_DRAIN_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration TERMINATION_POLL_INTERVAL = Duration.ofMillis(10);

    private ProcessUtils() {}

    public static ProcessResult executeProcess(final List<String> command) throws IOException {
        return executeProcess(ProcessConfig.builder().command(command).build());
    }

    /**
     * Executes a process and returns results from the process.
     *
     * <p>Stdout and stderr are read on background threads. After the process has exited or been
     * terminated, the remaining output is awaited for a limited time only. If a descendant still
     * holds one of the pipes open by then, the output captured so far is returned and the daemon
     * reader thread stays behind until the pipe is closed.
     *
     * <p>A process exceeding its timeout is terminated together with its descendants. This is best
     * effort, as it relies on snapshots of {@link ProcessHandle#descendants()}: processes spawned
     * after the last snapshot, or reparented because their parent exited before one was taken, are
     * not terminated.
     *
     * @throws IOException If the process could not be started or its output could not be read
     */
    public static ProcessResult executeProcess(final ProcessConfig config) throws IOException {
        if (logger.isDebugEnabled()) {
            logger.debug("Running command '{}'", String.join(" ", config.command()));
        }
        final var builder = new ProcessBuilder(config.command());
        Optional.ofNullable(config.directory()).map(Path::toFile).ifPresent(builder::directory);
        final var process = builder.start();

        final var terminating = new AtomicBoolean();
        final var descendants = new HashSet<ProcessHandle>();
        final var stdout =
                OutputCapture.start(
                        "stdout", process::inputReader, config.logLevelStdout(), terminating);
        final var stderr =
                OutputCapture.start(
                        "stderr", process::errorReader, config.logLevelStderr(), terminating);
        try {
            final var didProcessFinish = process.waitFor(config.timeout());
            if (!didProcessFinish) {
                terminating.set(true);
                terminateProcess(process, descendants);
            }

            final var drainDeadline = System.nanoTime() + STREAM_DRAIN_TIMEOUT.toNanos();
            final var stdoutLines = stdout.awaitLines(drainDeadline);
            final var stderrLines = stderr.awaitLines(drainDeadline);

            if (!didProcessFinish) {
                return new UnfinishedProcessResult(config.command(), stdoutLines, stderrLines);
            }
            final var exitValue = process.exitValue();
            logger.debug("Process finished with exit value {}", exitValue);
            return new FinishedProcessResult(exitValue, config.command(), stdoutLines, stderrLines);
        } catch (final InterruptedException e) {
            terminating.set(true);
            destroyForciblyWithDescendants(process, descendants);
            Thread.currentThread().interrupt();
            throw new WrappedException(e);
        } catch (final ExecutionException e) {
            terminating.set(true);
            destroyForciblyWithDescendants(process, descendants);
            if (e.getCause() instanceof final IOException cause) {
                throw new IOException("Failed to read process output", cause);
            }
            throw new WrappedException(e);
        } finally {
            stdout.reader().cancel(true);
            stderr.reader().cancel(true);
        }
    }

    // Signals are sent through ProcessHandle, because Process#destroy also closes the streams. That
    // loses output written during shutdown and can block while a reader is stuck on a pipe.
    private static void terminateProcess(
            final Process process, final Set<ProcessHandle> descendants)
            throws InterruptedException {
        final var handle = process.toHandle();
        captureDescendants(handle, descendants);
        descendants.forEach(ProcessHandle::destroy);
        handle.destroy();
        if (!awaitExit(handle, descendants, GRACEFUL_TERMINATION_TIMEOUT)) {
            destroyForciblyWithDescendants(process, descendants);
            awaitExit(handle, descendants, FORCIBLE_TERMINATION_TIMEOUT);
        }
    }

    private static void destroyForciblyWithDescendants(
            final Process process, final Set<ProcessHandle> descendants) {
        final var handle = process.toHandle();
        captureDescendants(handle, descendants);
        descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        handle.destroyForcibly();
    }

    /** Adds the current descendants of the parent and of all already known descendants. */
    private static void captureDescendants(
            final ProcessHandle parent, final Set<ProcessHandle> descendants) {
        final var known = new ArrayList<>(descendants);
        known.add(parent);
        known.forEach(handle -> handle.descendants().forEach(descendants::add));
    }

    private static boolean awaitExit(
            final ProcessHandle parent,
            final Set<ProcessHandle> descendants,
            final Duration timeout)
            throws InterruptedException {
        final var deadline = System.nanoTime() + timeout.toNanos();
        while (parent.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive)) {
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            Thread.sleep(TERMINATION_POLL_INTERVAL);
        }
        return true;
    }

    private static void readLines(
            final Supplier<BufferedReader> readerSupplier,
            final Level level,
            final String outputStreamName,
            final List<String> lines,
            final AtomicBoolean terminating)
            throws IOException {
        try (final var reader = readerSupplier.get()) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                logger.atLevel(level).log("{}: {}", outputStreamName, line);
                // Once abandoned, keep draining so that a remaining writer is not blocked.
                if (!Thread.currentThread().isInterrupted()) {
                    lines.add(line);
                }
            }
        } catch (final IOException e) {
            if (!terminating.get()) {
                throw e;
            }
            logger.debug("Stopped reading {} stream: {}", outputStreamName, e.getMessage());
        }
    }

    /** Output of one stream, collected by a daemon thread. */
    private record OutputCapture(String streamName, List<String> lines, FutureTask<Void> reader) {

        static OutputCapture start(
                final String streamName,
                final Supplier<BufferedReader> readerSupplier,
                final Level level,
                final AtomicBoolean terminating) {
            final var lines = Collections.synchronizedList(new ArrayList<String>());
            final var reader =
                    new FutureTask<Void>(() -> {
                        readLines(readerSupplier, level, streamName, lines, terminating);
                        return null;
                    });
            new ThreadFactoryBuilder()
                    .setNameFormat("process-" + streamName)
                    .setDaemon(true)
                    .build()
                    .newThread(reader)
                    .start();
            return new OutputCapture(streamName, lines, reader);
        }

        /**
         * Returns the lines of the stream. If it is not fully read by the deadline, the lines
         * captured so far are returned. The stream is deliberately not closed then, as that can
         * block for as long as the reader does.
         */
        List<String> awaitLines(final long deadlineNanos)
                throws InterruptedException, ExecutionException {
            try {
                reader.get(deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (final TimeoutException e) {
                logger.warn(
                        "Process {} is still open, returning the output captured so far",
                        streamName);
                reader.cancel(true);
            }
            synchronized (lines) {
                return List.copyOf(lines);
            }
        }
    }
}
