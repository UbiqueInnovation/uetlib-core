package ch.uetlib.core.service;

import java.io.IOException;
import java.util.function.Function;

public class InputDataLoaderServiceMapper<T, R> implements InputDataLoaderService<R> {

    private final InputDataLoaderService<T> service;

    private final Function<T, R> mapper;

    public InputDataLoaderServiceMapper(
            final InputDataLoaderService<T> service, final Function<T, R> mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @Override
    public DataAndFileProvider<R> loadData() throws IOException {
        final var loaded = service.loadData();
        try {
            return loaded.map(mapper);
        } catch (final Throwable e) {
            // The caller gets nothing to close, so the files have to be closed here.
            try {
                loaded.close();
            } catch (final IOException closeException) {
                e.addSuppressed(closeException);
            }
            throw e;
        }
    }
}
