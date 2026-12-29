package ch.uetlib.core.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.uetlib.core.io.FileProvider;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

/** Covers {@link InputCollectionLoaderServiceMapper} as well. */
class InputDataLoaderServiceMapperTest {

    private static final String FILE = "numbers.csv";
    private static final byte[] CONTENT = "1,2".getBytes(StandardCharsets.UTF_8);

    private final FileProvider fileProvider = FileProvider.of(CONTENT);

    @Test
    void mapsTheDataAndKeepsTheFiles() throws IOException {
        final InputDataLoaderService<String> service =
                () -> DataAndFileProvider.of("1", FILE, fileProvider);

        assertDataAndFiles(1, service.map(Integer::valueOf));
    }

    @Test
    void mapsEveryElementAndKeepsTheFiles() throws IOException {
        final InputCollectionLoaderService<String> service =
                () -> DataAndFileProvider.of(List.of("1", "2"), FILE, fileProvider);

        assertDataAndFiles(List.of(1, 2), service.mapCollection(Integer::valueOf));
    }

    @Test
    void closesTheFilesIfTheMapperFails() throws IOException {
        final var file = fileProvider.file();
        final InputDataLoaderService<String> service =
                () -> DataAndFileProvider.of("a", FILE, fileProvider);
        final var mapped = service.map(Integer::valueOf);

        assertThrows(NumberFormatException.class, mapped::loadData);

        assertFalse(file.exists());
    }

    @Test
    void closesTheFilesIfTheMapperFailsForAnElement() throws IOException {
        final var file = fileProvider.file();
        final InputCollectionLoaderService<String> service =
                () -> DataAndFileProvider.of(List.of("1", "a"), FILE, fileProvider);
        final var mapped = service.mapCollection(Integer::valueOf);

        assertThrows(NumberFormatException.class, mapped::loadData);

        assertFalse(file.exists());
    }

    @Test
    void aFailureToCloseDoesNotHideTheMapperFailure() {
        final var closeException = new IOException("close failed");
        final InputDataLoaderService<String> service =
                () -> DataAndFileProvider.of("a", FILE, new FailingToClose(closeException));
        final var mapped = service.map(Integer::valueOf);

        final var exception = assertThrows(NumberFormatException.class, mapped::loadData);

        assertSame(closeException, exception.getSuppressed()[0]);
    }

    private static <T> void assertDataAndFiles(
            final T expected, final InputDataLoaderService<T> service) throws IOException {
        final File file;
        try (final var loaded = service.loadData()) {
            assertEquals(expected, loaded.data());
            assertEquals(Set.of(FILE), loaded.fileProviders().keySet());
            file = loaded.fileProviders().get(FILE).file();
            assertArrayEquals(CONTENT, Files.readAllBytes(file.toPath()));
        }
        assertFalse(file.exists());
    }

    private record FailingToClose(IOException exception) implements FileProvider {

        @Override
        public File file() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() throws IOException {
            throw exception;
        }
    }
}
