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
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

public final class ProcessUtils {

    private static final Logger logger = LoggerFactory.getLogger(ProcessUtils.class);
    private static final Duration GRACEFUL_TERMINATION_TIMEOUT = Duration.ofMillis(200);
    private static final Duration FORCIBLE_TERMINATION_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration STREAM_DRAIN_TIMEOUT = Duration.ofSeconds(1);

    private ProcessUtils() {}

    public static ProcessResult executeProcess(final List<String> command) throws IOException {
        return executeProcess(ProcessConfig.builder().command(command).build());
    }

    /**
     * Executes a process and returns results from the process.
     *
     * @throws IOException If the process could not be started
     */
    public static ProcessResult executeProcess(final ProcessConfig config) throws IOException {
        if (logger.isDebugEnabled()) {
            logger.debug("Running command '{}'", String.join(" ", config.command()));
        }
        final var builder = new ProcessBuilder(config.command());
        Optional.ofNullable(config.directory()).map(Path::toFile).ifPresent(builder::directory);
        final var process = builder.start();

        final var stdOutExecutor =
                Executors.newSingleThreadExecutor(threadFactory("process-stdout"));
        final var stdErrExecutor =
                Executors.newSingleThreadExecutor(threadFactory("process-stderr"));
        try {
            final var stdoutFuture =
                    stdOutExecutor.submit(() ->
                            processOutputLines(
                                    process::inputReader, config.logLevelStdout(), "stdout"));
            final var stderrFuture =
                    stdErrExecutor.submit(() ->
                            processOutputLines(
                                    process::errorReader, config.logLevelStderr(), "stderr"));
            final var didProcessFinish = process.waitFor(config.timeout());

            if (!didProcessFinish) {
                terminateProcess(process);
                final var stdout =
                        collectOutputAfterTermination(
                                stdoutFuture, process.getInputStream(), "stdout");
                final var stderr =
                        collectOutputAfterTermination(
                                stderrFuture, process.getErrorStream(), "stderr");
                return new UnfinishedProcessResult(config.command(), stdout, stderr);
            }

            final var stdout = stdoutFuture.get();
            final var stderr = stderrFuture.get();
            final var exitValue = process.exitValue();
            logger.debug("Process finished with exit value {}", exitValue);
            return new FinishedProcessResult(exitValue, config.command(), stdout, stderr);
        } catch (final InterruptedException e) {
            destroyForciblyWithDescendants(process);
            Thread.currentThread().interrupt();
            throw new WrappedException(e);
        } catch (final ExecutionException e) {
            destroyForciblyWithDescendants(process);
            throw new WrappedException(e);
        } finally {
            stdOutExecutor.shutdownNow();
            stdErrExecutor.shutdownNow();
        }
    }

    private static void terminateProcess(final Process process) throws InterruptedException {
        final var descendants = process.descendants().toList();
        descendants.forEach(ProcessHandle::destroy);
        process.destroy();
        if (!process.waitFor(GRACEFUL_TERMINATION_TIMEOUT)) {
            descendants.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(FORCIBLE_TERMINATION_TIMEOUT);
        }
    }

    private static void destroyForciblyWithDescendants(final Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static List<String> collectOutputAfterTermination(
            final Future<List<String>> future,
            final InputStream stream,
            final String outputStreamName)
            throws InterruptedException, ExecutionException {
        try {
            return future.get(STREAM_DRAIN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            logger.debug(
                    "Timed out draining {} after process termination; closing stream",
                    outputStreamName);
            closeQuietly(stream);
            future.cancel(true);
            return List.of();
        } catch (final CancellationException e) {
            return List.of();
        }
    }

    private static void closeQuietly(final InputStream stream) {
        try {
            stream.close();
        } catch (final IOException ignored) {
            // Stream is already closed or broken after process termination.
        }
    }

    private static List<String> processOutputLines(
            final Supplier<BufferedReader> readerSupplier,
            final Level level,
            final String outputStreamName) {
        final var lines = new ArrayList<String>();
        try (final var reader = readerSupplier.get()) {
            for (var line = reader.readLine(); line != null; line = reader.readLine()) {
                logger.atLevel(level).log("{}: {}", outputStreamName, line);
                lines.add(line);
            }
        } catch (final IOException e) {
            logger.debug("Stopped reading {} stream: {}", outputStreamName, e.getMessage());
        }
        return List.copyOf(lines);
    }

    private static ThreadFactory threadFactory(final String name) {
        return new ThreadFactoryBuilder().setNameFormat(name).build();
    }
}
