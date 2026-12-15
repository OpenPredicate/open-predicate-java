package tech.openpredicate.spring.boot.web;

import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tech.openpredicate.Problem;

/**
 * A rejected filter as RFC 9457 problem details (§8): the condition's {@code type} URI and title,
 * the JSON Pointer at the offending clause, and the recovery members ({@code queryableFields},
 * {@code acceptedOperators}, {@code accepted}).
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class OpenPredicateProblemHandler {

    @ExceptionHandler(Problem.class)
    public ResponseEntity<ProblemDetail> handle(Problem problem) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(toProblemDetail(problem));
    }

    public static ProblemDetail toProblemDetail(Problem problem) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, problem.detail());
        detail.setType(URI.create(problem.condition().type()));
        detail.setTitle(problem.condition().title());
        if (problem.pointer() != null) {
            detail.setProperty("pointer", problem.pointer());
        }
        problem.extra().forEach(detail::setProperty);
        return detail;
    }
}
