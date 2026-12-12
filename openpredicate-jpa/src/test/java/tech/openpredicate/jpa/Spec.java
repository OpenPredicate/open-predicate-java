package tech.openpredicate.jpa;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/**
 * Where the specification checkout is: {@code $OPENPREDICATE_SPEC}, or the {@code openpredicate.spec}
 * system property the build sets to {@code ../open-predicate}. The conformance vectors are the
 * specification's, not this library's.
 */
final class Spec {

    static final Path ROOT = locate();

    private Spec() {}

    private static Path locate() {
        String configured = System.getenv("OPENPREDICATE_SPEC");
        if (configured == null || configured.isBlank()) {
            configured = System.getProperty("openpredicate.spec", "../../open-predicate");
        }
        Path root = Path.of(configured).toAbsolutePath().normalize();
        if (!Files.exists(root.resolve("SPEC.md"))) {
            throw new IllegalStateException(root + " is not a checkout of OpenPredicate/open-predicate: set OPENPREDICATE_SPEC");
        }
        return root;
    }

    static Path path(String first, String... more) {
        return ROOT.resolve(Path.of(first, more));
    }

    static JsonNode json(String first, String... more) {
        try {
            return StrictJson.parse(Files.readAllBytes(path(first, more)));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    static JsonNode parse(String json) {
        return StrictJson.parse(json);
    }
}
