package tech.openpredicate.spring.boot;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import tech.openpredicate.Limits;
import tech.openpredicate.jpa.OpenPredicateSpecifications;

/**
 * The application's {@link SearchResources}: every {@link SearchResource} bean, and every resource
 * under {@code openpredicate.resources}.
 */
@AutoConfiguration
@ConditionalOnClass(OpenPredicateSpecifications.class)
@EnableConfigurationProperties(OpenPredicateProperties.class)
public class OpenPredicateAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SearchResources openPredicateSearchResources(OpenPredicateProperties properties,
            ObjectProvider<SearchResource<?>> declared) {
        List<SearchResource<?>> resources = new ArrayList<>(declared.orderedStream().toList());
        properties.getResources().forEach((name, resource) -> resources.add(fromProperties(name, resource)));
        return new SearchResources(resources);
    }

    static SearchResource<?> fromProperties(String name, OpenPredicateProperties.ResourceProperties properties) {
        if (properties.getEntity() == null) {
            throw new IllegalStateException("openpredicate.resources." + name + ".entity is required");
        }
        return build(name, properties.getEntity(), properties);
    }

    private static <T> SearchResource<T> build(String name, Class<T> entity, OpenPredicateProperties.ResourceProperties p) {
        SearchResource.Builder<T> builder = SearchResource.builder(name, entity).binding(b -> {
            p.getFields().forEach(b::field);
            p.getAttributes().forEach(b::field);
            b.exclude(p.getExclude().toArray(String[]::new));
            b.absentWhenNull(p.getAbsentWhenNull().toArray(String[]::new));
            p.getPresence().forEach(b::presence);
            if (p.getDocument() != null) {
                b.document(p.getDocument());
            }
        });
        if (p.getResourceSchema() != null) {
            builder.resourceSchema(p.getResourceSchema());
        }
        builder.filterSchema(p.getFilterSchema()).capabilities(p.getCapabilities()).filterMember(p.getFilterMember());
        if (p.getMaxDepth() != null || p.getMaxClauses() != null || p.getMaxSetLength() != null) {
            builder.limits(new Limits(
                    p.getMaxDepth() != null ? p.getMaxDepth() : Limits.DEFAULTS.maxDepth(),
                    p.getMaxClauses() != null ? p.getMaxClauses() : Limits.DEFAULTS.maxClauses(),
                    p.getMaxSetLength() != null ? p.getMaxSetLength() : Limits.DEFAULTS.maxSetLength()));
        }
        builder.endpoint(p.getEndpoint().getPath()).responseFields(p.getEndpoint().getResponseFields());
        return builder.build();
    }
}
