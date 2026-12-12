package tech.openpredicate.spring.boot.web;

import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tech.openpredicate.spring.boot.OpenPredicateAutoConfiguration;
import tech.openpredicate.spring.boot.SearchResources;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spring MVC support: {@code @OpenPredicateFilter} parameters, §8 problems as
 * {@code application/problem+json}, and the search endpoints of resources that declare a path.
 */
@AutoConfiguration(after = OpenPredicateAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(DispatcherServlet.class)
public class OpenPredicateWebMvcAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OpenPredicateProblemHandler openPredicateProblemHandler() {
        return new OpenPredicateProblemHandler();
    }

    @Bean
    public WebMvcConfigurer openPredicateFilterArgumentResolverConfigurer(SearchResources resources) {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new OpenPredicateFilterArgumentResolver(resources));
            }
        };
    }

    @Bean
    public SearchEndpointRegistrar openPredicateSearchEndpointRegistrar(SearchResources resources,
            ApplicationContext context, ObjectProvider<JsonMapper> mapper) {
        return new SearchEndpointRegistrar(resources, context, mapper);
    }
}
