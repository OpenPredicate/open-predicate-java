package tech.openpredicate.spring.boot.web;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.repository.support.Repositories;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tech.openpredicate.StrictJson;
import tech.openpredicate.spring.boot.SearchResource;
import tech.openpredicate.spring.boot.SearchResources;
import tools.jackson.databind.json.JsonMapper;

/** Registers a {@link SearchEndpoint} for every resource with an endpoint path, once the context is up. */
public final class SearchEndpointRegistrar implements SmartInitializingSingleton {

    private final SearchResources resources;
    private final ApplicationContext context;
    private final ObjectProvider<JsonMapper> mapper;

    public SearchEndpointRegistrar(SearchResources resources, ApplicationContext context, ObjectProvider<JsonMapper> mapper) {
        this.resources = resources;
        this.context = context;
        this.mapper = mapper;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (resources.all().stream().noneMatch(r -> r.endpoint().isPresent())) {
            return;
        }
        RequestMappingHandlerMapping mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        Repositories repositories = new Repositories(context);
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.setReadOnly(true);
        JsonMapper json = mapper.getIfAvailable(() -> StrictJson.MAPPER);
        for (SearchResource<?> resource : resources.all()) {
            if (resource.endpoint().isPresent()) {
                register(mapping, endpoint(resource, repositories, transactions, json), resource.endpoint().get());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> SearchEndpoint<T> endpoint(SearchResource<T> resource, Repositories repositories,
            TransactionTemplate transactions, JsonMapper json) {
        Object repository = repositories.getRepositoryFor(resource.entityType()).orElseThrow(() -> new IllegalStateException(
                "search resource \"" + resource.name() + "\" has an endpoint, but there is no repository for "
                        + resource.entityType().getName()));
        if (!(repository instanceof JpaSpecificationExecutor<?> executor)) {
            throw new IllegalStateException("the repository for " + resource.entityType().getName()
                    + " must extend JpaSpecificationExecutor for search resource \"" + resource.name() + "\"");
        }
        return new SearchEndpoint<>(resource, (JpaSpecificationExecutor<T>) executor, transactions, json);
    }

    private static void register(RequestMappingHandlerMapping mapping, SearchEndpoint<?> endpoint, String path) {
        RequestMappingInfo.BuilderConfiguration options = mapping.getBuilderConfiguration();
        try {
            Method search = SearchEndpoint.class.getMethod("search", HttpServletRequest.class, Pageable.class);
            Method capabilities = SearchEndpoint.class.getMethod("capabilities", WebRequest.class);
            Method filterSchema = SearchEndpoint.class.getMethod("filterSchema");
            mapping.registerMapping(RequestMappingInfo.paths(path).methods(RequestMethod.POST)
                    .produces(MediaType.APPLICATION_JSON_VALUE).options(options).build(), endpoint, search);
            List<String> documents = new ArrayList<>(List.of(endpoint.capabilitiesPath(), endpoint.filterSchemaPath()));
            documents.addAll(endpoint.legacyPaths());
            for (String document : documents) {
                Method handler = document.endsWith("/capabilities") ? capabilities : filterSchema;
                mapping.registerMapping(RequestMappingInfo.paths(document).methods(RequestMethod.GET, RequestMethod.HEAD)
                        .options(options).build(), endpoint, handler);
            }
        } catch (NoSuchMethodException error) {
            throw new IllegalStateException(error);
        }
    }
}
