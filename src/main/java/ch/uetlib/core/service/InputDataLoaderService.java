package ch.uetlib.core.service;

import java.io.IOException;
import java.util.function.Function;

public interface InputDataLoaderService<T> {

    /**
     * Loads the data together with the files it was read from.
     *
     * @return the data and its files, has to be closed by the caller to delete temporary files
     * @throws IOException if the data cannot be loaded
     */
    DataAndFileProvider<T> loadData() throws IOException;

    default <R> InputDataLoaderService<R> map(final Function<T, R> mapper) {
        return new InputDataLoaderServiceMapper<>(this, mapper);
    }
}
