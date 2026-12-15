package tech.openpredicate.jpa;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** How {@link OpenPredicateSpecifications#compile(tools.jackson.databind.JsonNode, JpaBinding, Options)} compiles. Immutable. */
public final class Options {

    /** Every implemented profile, and pointers under {@code /filter}. */
    public static final Options DEFAULT = builder().build();

    private final Set<String> profiles;
    private final String pointerPrefix;

    private Options(Builder builder) {
        this.profiles = Collections.unmodifiableSet(new LinkedHashSet<>(builder.profiles));
        this.pointerPrefix = builder.pointerPrefix;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The profiles an endpoint offers (§2.1). An operator outside them is {@code unsupported-operator}. */
    public Set<String> profiles() {
        return profiles;
    }

    /** Where the filter sits in the request body, for the JSON Pointers in problems (§8). */
    public String pointerPrefix() {
        return pointerPrefix;
    }

    @Override
    public String toString() {
        return "Options[profiles=" + profiles + ", pointerPrefix=" + pointerPrefix + "]";
    }

    /** Configures {@link Options}. */
    public static final class Builder {
        private Set<String> profiles = OpenPredicateSpecifications.IMPLEMENTED_PROFILES;
        private String pointerPrefix = "/filter";

        private Builder() {}

        /**
         * A subset of {@link OpenPredicateSpecifications#IMPLEMENTED_PROFILES}: what the compiler
         * offers, not what a capability document may claim. {@code core} is always included. The
         * binding may still decline part of a profile on a path, {@code $exists} on a column that
         * cannot tell absent from null among them ({@link JpaBinding#declinedOperators(String)}),
         * and a capability document then leaves that profile out of {@code profiles} (§2.1).
         *
         * @throws IllegalArgumentException for a profile this compiler does not implement
         */
        public Builder profiles(Set<String> profiles) {
            Set<String> chosen = new LinkedHashSet<>();
            chosen.add("core");
            for (String profile : profiles) {
                if (!OpenPredicateSpecifications.IMPLEMENTED_PROFILES.contains(profile)) {
                    throw new IllegalArgumentException("this compiler does not implement the " + profile + " profile; it implements "
                            + String.join(", ", OpenPredicateSpecifications.IMPLEMENTED_PROFILES));
                }
                chosen.add(profile);
            }
            this.profiles = chosen;
            return this;
        }

        public Builder profiles(String... profiles) {
            return profiles(Set.of(profiles));
        }

        public Builder pointerPrefix(String pointerPrefix) {
            this.pointerPrefix = Objects.requireNonNull(pointerPrefix, "pointerPrefix");
            return this;
        }

        public Options build() {
            return new Options(this);
        }
    }
}
