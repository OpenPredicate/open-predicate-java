package tech.openpredicate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import tools.jackson.databind.JsonNode;

/**
 * Where the specification checkout is. The fixtures and vectors are the specification's, so the
 * tests read them from a checkout of OpenPredicate/open-predicate: the {@code openpredicate.spec}
 * system property (the build sets it to {@code ../open-predicate}), or {@code $OPENPREDICATE_SPEC}.
 */
public final class Spec {

    public static final Path ROOT = locate();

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

    public static Path path(String first, String... more) {
        return ROOT.resolve(Path.of(first, more));
    }

    public static JsonNode json(String first, String... more) {
        try {
            return StrictJson.parse(Files.readAllBytes(path(first, more)));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
