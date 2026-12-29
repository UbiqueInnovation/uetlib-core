package ch.uetlib.core.service;

import java.io.IOException;
import java.util.Collection;
import java.util.function.Function;

public class InputCollectionLoaderServiceMapper<T, R> implements InputCollectionLoaderService<R> {

    private final InputCollectionLoaderService<T> service;

    private final Function<T, R> mapper;

    public InputCollectionLoaderServiceMapper(
            final InputCollectionLoaderService<T> service, final Function<T, R> mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @Override
    public DataAndFileProvider<Collection<R>> loadData() throws IOException {
        return new InputDataLoaderServiceMapper<Collection<T>, Collection<R>>(
                        service, collection -> collection.stream().map(mapper).toList())
                .loadData();
    }
}
