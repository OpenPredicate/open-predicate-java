package tech.openpredicate.spring.boot;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Resolves a handler method's {@code Specification<T>} parameter from the OpenPredicate filter in
 * the request body: parsed strictly, validated, and compiled with the resource's binding. A rejected
 * filter becomes a 400 {@code application/problem+json} response naming the §8 condition.
 *
 * <pre>{@code
 * @PostMapping("/pets/search")
 * Page<PetView> search(@OpenPredicateFilter Specification<Pet> filter, Pageable page) {
 *     return pets.findAll(filter, page).map(PetView::of);
 * }
 * }</pre>
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OpenPredicateFilter {

    /** The search resource's name. Empty: the one resource for the specification's entity type. */
    String value() default "";
}
