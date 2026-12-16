package ch.uetlib.core.jackson;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.exc.MismatchedInputException;

import java.util.Objects;

class JsonMapperUtilsTest {

    @Test
    void includesStringSourceInDeserializationErrorsByDefault() {
        final var json = "[\"example\"]";
        final var mapper = JsonMapperUtils.jsonMapper();

        final var exception =
                assertThrows(
                        MismatchedInputException.class,
                        () -> mapper.readValue(json, Integer.class));

        assertTrue(Objects.requireNonNull(exception.getMessage()).contains(json));
    }
}
