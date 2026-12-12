# OpenPredicate for Java

[OpenPredicate](https://openpredicate.tech) for Java and Spring: validate a filter, and compile it to
a Spring Data JPA `Specification<T>` with every operand bound as a parameter.

**Status: in development, not yet on Maven Central.** The specification is the authority: where
this library and SPEC.md disagree, SPEC.md is right, and the disagreement is a bug here.

## Modules

| Module | What it is |
| --- | --- |
| `openpredicate-core` | Strict parsing (§2.3), two-stage validation with the §7 limits, and the five §8 problems. Jackson 3 and a JSON Schema validator; no framework. |

## Use

```java
FilterValidator validator = FilterValidator.builder()
        .filterSchema(petFilterSchema)          // generated: npx @open-predicate/open-predicate pet.schema.json
        .capabilities(petCapabilities)          // its limits and profiles are used
        .build();

JsonNode body = StrictJson.parse(requestBody);  // a repeated member name is malformed-query
Optional<Problem> problem = validator.validate(body.get("filter"));
problem.map(Problem::toMap);                    // application/problem+json, SPEC.md §8
```

`FilterValidator` checks the published grammar first, then the §7 limits, then the resource's
generated filter schema, so that a misspelled operator (`malformed-query`), an operator the
endpoint does not offer (`unsupported-operator`), a field it does not expose (`unknown-field`) and
a value outside a field's domain (`invalid-operand`) are told apart. Each `Problem` carries a JSON
Pointer at the offending clause.

## Development

Java 17 or later. The tests read the specification's fixtures from a checkout of
[OpenPredicate/open-predicate](https://github.com/OpenPredicate/open-predicate), at
`$OPENPREDICATE_SPEC` or `../open-predicate`.

```bash
git clone https://github.com/OpenPredicate/open-predicate ../open-predicate
./mvnw verify
```
