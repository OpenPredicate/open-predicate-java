# OpenPredicate for Java

[OpenPredicate](https://openpredicate.tech) for Java and Spring: validate a filter, and compile it to
a Spring Data JPA `Specification<T>` with every operand bound as a parameter.

**Status: in development, not yet on Maven Central.** The specification is the authority: where
this library and SPEC.md disagree, SPEC.md is right, and the disagreement is a bug here.

## Modules

| Module | What it is |
| --- | --- |
| `openpredicate-core` | Strict parsing (§2.3), two-stage validation with the §7 limits, the five §8 problems, and the per-resource filter-schema generator. Jackson 3 and a JSON Schema validator; no framework. |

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

## Generate a resource's filter schema

`FilterSchemaGenerator` is a port of the specification's `tools/generate-filter-schema.mjs`: from a
resource's JSON Schema it derives the filter schema `FilterValidator` takes, and its §2.2
capability document. It produces what the Node generator produces, byte for byte through `toJson`.

```java
FilterSchemaOptions options = FilterSchemaOptions.builder()
        .id("https://api.example.com/schemas/pet.filter.json")
        .profiles("core", "strings", "ranges", "collections")
        .dropOperators("$contains")
        .build();                               // or FilterSchemaOptions.fromJson(config, configDirectory)
FilterSchemaGenerator.Result result = FilterSchemaGenerator.generateFilterSchema(petSchema, options);
result.warnings().forEach(log::warn);           // what the selection cost, as the CLI prints it
String file = FilterSchemaGenerator.toJson(result.schema());
```

## Development

Java 17 or later. The tests read the specification's fixtures from a checkout of
[OpenPredicate/open-predicate](https://github.com/OpenPredicate/open-predicate), at
`$OPENPREDICATE_SPEC` or `../open-predicate`.

```bash
git clone https://github.com/OpenPredicate/open-predicate ../open-predicate
./mvnw verify
```

`DifferentialTest` runs that checkout's `tools/generate-filter-schema.mjs` under Node (20.10 or
later, on the PATH or at `$NODE`) and compares its output with the port's over a corpus of about
two thousand resource schemas and option sets. Without Node it is skipped locally; on CI it fails.
