package tech.openpredicate.spring.boot.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import tech.openpredicate.spring.boot.OpenPredicateFilter;
import tech.openpredicate.spring.boot.SearchResource;
import tech.openpredicate.spring.boot.SearchResources;

/** Resolves {@code @OpenPredicateFilter Specification<T>} parameters. */
public final class OpenPredicateFilterArgumentResolver implements HandlerMethodArgumentResolver {

    private final SearchResources resources;

    public OpenPredicateFilterArgumentResolver(SearchResources resources) {
        this.resources = resources;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(OpenPredicateFilter.class)
                && Specification.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        SearchResource<?> resource = resourceFor(parameter);
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            throw new IllegalStateException("@OpenPredicateFilter needs a servlet request");
        }
        return FilterRequests.specification(request, resource);
    }

    private SearchResource<?> resourceFor(MethodParameter parameter) {
        OpenPredicateFilter annotation = parameter.getParameterAnnotation(OpenPredicateFilter.class);
        String name = annotation == null ? "" : annotation.value();
        if (!name.isEmpty()) {
            return resources.byName(name).orElseThrow(() -> new IllegalStateException(
                    "no search resource named \"" + name + "\" for " + parameter));
        }
        Class<?> entity = ResolvableType.forMethodParameter(parameter).as(Specification.class).getGeneric(0).resolve();
        if (entity == null) {
            throw new IllegalStateException("cannot tell the entity type of " + parameter + "; name the resource");
        }
        return resources.byEntity(entity).orElseThrow(() -> new IllegalStateException(
                "no search resource for " + entity.getName() + " (" + parameter + ")"));
    }
}
