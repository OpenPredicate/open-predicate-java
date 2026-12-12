package tech.openpredicate.spring.boot;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The application's search resources, by name and by entity type. */
public final class SearchResources {

    private final Map<String, SearchResource<?>> byName = new LinkedHashMap<>();

    public SearchResources(Collection<SearchResource<?>> resources) {
        for (SearchResource<?> resource : resources) {
            SearchResource<?> previous = byName.putIfAbsent(resource.name(), resource);
            if (previous != null) {
                throw new IllegalStateException("two search resources are named \"" + resource.name() + "\"");
            }
        }
    }

    public Optional<SearchResource<?>> byName(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    /** The one resource for {@code entityType}; ambiguous when there are several. */
    @SuppressWarnings("unchecked")
    public <T> Optional<SearchResource<T>> byEntity(Class<T> entityType) {
        List<SearchResource<?>> matching = byName.values().stream().filter(r -> r.entityType().equals(entityType)).toList();
        if (matching.size() > 1) {
            throw new IllegalStateException("several search resources are for " + entityType.getName()
                    + "; name one in @OpenPredicateFilter");
        }
        return matching.stream().findFirst().map(r -> (SearchResource<T>) r);
    }

    public Collection<SearchResource<?>> all() {
        return byName.values();
    }
}
