# OpenPredicate for Java

[OpenPredicate](https://openpredicate.tech) for Java and Spring: validate a filter, and compile it to
a Spring Data JPA `Specification<T>` with every operand bound as a parameter.

**Status: 0.2.0, on Maven Central**, implementing grammar `0.8.0` for specification 0.8.0. 0.1.0 implements `0.4.0`, which accepts the same filters. The specification is the
authority: where this library and SPEC.md disagree, SPEC.md is right, and the disagreement is a bug
here.

## Modules

| Module | What it is |
| --- | --- |
| `openpredicate-core` | Strict parsing (§2.3), validation in four stages (the grammar, the §7 limits, the resource's filter schema, the §5.5 escapes), the five §8 problems, and the per-resource filter-schema generator. Jackson 3 and a JSON Schema validator; no framework. |
| `openpredicate-jpa` | Compiles a validated filter to a Spring Data JPA `Specification<T>`, over typed entity attributes and a PostgreSQL `jsonb` document. Hibernate ORM 7, PostgreSQL. |
| `openpredicate-spring-boot-autoconfigure` | Spring Boot 4 auto-configuration: search resources from configuration or beans, an `@OpenPredicateFilter` argument resolver, §8 problems as `ProblemDetail`, and an opt-in search endpoint. |
| `openpredicate-spring-boot-starter` | The dependency to add: the auto-configuration, Spring Data JPA and Spring MVC, and no code of its own. |
| `examples/spring-boot-search` | An example, never published: a search API over Spring Data JPA declared entirely in `application.yaml`, with its capability document and filter schema, plus an endpoint of the application's own that takes the same filter through `@OpenPredicateFilter`. See [its README](examples/spring-boot-search/README.md). |
| `examples/spring-ai-mcp` | An example, never published: a Spring AI MCP server whose `search_pets` tool takes a filter, with the generated filter schema as its input schema and every rejection an `isError` result carrying the §8 problem. See [its README](examples/spring-ai-mcp/README.md). |

## Use

```java
FilterValidator validator = FilterValidator.builder()
        .filterSchema(petFilterSchema)          // generated: npx @open-predicate/open-predicate pet.schema.json
        .capabilities(petCapabilities)          // optional (§2.2): its limits and profiles are used
        .build();

JsonNode body = StrictJson.parse(requestBody);  // a repeated member name is malformed-query
Optional<Problem> problem = validator.validate(body.get("filter"));
problem.map(Problem::toMap);                    // application/problem+json, SPEC.md §8
```

`FilterValidator` checks the published grammar first, then the §7 limits, then the resource's
generated filter schema, then the one `$like` escape rule a schema cannot state, so that a
misspelled operator (`malformed-query`), an operator the endpoint does not offer
(`unsupported-operator`), a field it does not expose (`unknown-field`) and a value outside a
field's domain (`invalid-operand`) are told apart. The clauses and nesting inside `$some` and
`$every` count toward the limits like any other. Each `Problem` carries a JSON Pointer at the
offending clause and what to write instead (§8): `acceptedOperators` for `unsupported-operator`,
the operators accepted where the clause was written (on that path, or the logical operators, for
a logical one); `queryableFields` for `unknown-field`, the record's fields, or, inside a
quantifier, the members its elements hold, as written there; `accepted` for `invalid-operand`.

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

## Spring Data JPA

`openpredicate-jpa` turns a filter that `FilterValidator` accepted into a `Specification<T>`. A
`JpaBinding` says what a filter may name (the §3.5 allowlist, which is required) and where each
path is stored.

```java
@Entity
class Pet {
    @Id String id;
    String name;
    @Enumerated(EnumType.STRING) Status status;      // matched by name: "AVAILABLE"
    LocalDate born;                                   // compared as a date: {"$gte": "2020-01-01"}
    @Embedded Shelter shelter;                        // shelter.city
    @ManyToOne Owner owner;                           // owner.name, a left join
    @ElementCollection Set<String> tags;              // {"tags": {"$some": {"$in": ["calm"]}}}
    @OneToMany(mappedBy = "pet") List<Vaccination> vaccinations;
}

interface PetRepository extends JpaRepository<Pet, String>, JpaSpecificationExecutor<Pet> {}

JpaBinding<Pet> pets = JpaBinding.builder(Pet.class)
        .fields("name", "status", "born", "shelter.*", "owner.name", "tags",
                "vaccinations")                       // and its elements' members, inside a quantifier
        .field("chip", "microchip")                   // a filter path stored under another attribute
        .exclude("vaccinations.vetNotes")             // a member kept private (§3.5)
        .absentWhenNull("born", "vaccinations.boosterDue")   // NULL is a member the record lacks (§4.2)
        .build();                                     // checked against the entity: a typo fails here

JsonNode body = StrictJson.parse(requestBody);
validator.check(body.get("filter"));
Specification<Pet> spec = OpenPredicateSpecifications.compile(body.get("filter"), pets);  // throws Problem
Page<Pet> page = repository.findAll(spec, PageRequest.of(0, 20, Sort.by("name")));
```

`compile` checks the filter against the binding and the entity's annotations, so a `Problem`
(`unknown-field`, `unsupported-operator`, `invalid-operand`) comes from `compile`, not from inside
the query.

**What a filter may name.** Exposing an array exposes its elements, members included (§3.5):
with `vaccinations` listed, `{"vaccinations": {"$some": {"vaccine": "rabies"}}}` is accepted, at
every depth of nested quantifiers. A member the entity's elements cannot hold is `unknown-field`,
and so is an association out of an element (a back-reference to the record, say), unless it is
listed (`vaccinations.pet.name`). In a document the compiler cannot know what the elements hold;
the filter schema does, and `FilterValidator` checks it there. A member named beneath an index
(`vaccinations[0].vaccine`) is a path of its own and is listed on its own. `.exclude(...)` keeps a
path private where an entry ending in `.*` or an array would expose it: the path is
`unknown-field`, and the array or object holding it declines `$some`, `$every`, `$hasAll`, `$eq`,
`$ne`, `$in` and `$nin` (`unsupported-operator`), which would compare it, and keeps `$size`,
`$exists` and `$isNull`. Without exclusions, an array exposes everything its elements hold. `Options.builder().profiles(Set.of("core", "strings")).pointerPrefix("/filter").build()`
narrows the profiles; an operator outside them is `unsupported-operator`, never dropped, and the
problem lists the operators accepted there as `acceptedOperators` (§8). The compiler implements
`core`, `strings`, `ranges` and `collections`, in full wherever the storage can answer them: what a
path cannot, such as `$exists` on a column that cannot tell absent from null (below), it declines
there.

**Typed attributes.** A path whose first key is a persistent attribute is read from the entity:
basic attributes, embeddables and associations to one entity (left joins), lists with an
`@OrderColumn` by index (`tags[0]`), and `@ElementCollection`, `@OneToMany` and `@ManyToMany`
collections for `$some`, `$every`, `$hasAll` and `$size`, each quantifier its own correlated
`EXISTS` (§5.9). `String` and enums (by `name()`) are strings; `LocalDate`, `OffsetDateTime` and
`Instant` are RFC 3339 strings, parsed into the attribute's type and compared chronologically;
the numeric types are numbers; `Boolean` is a boolean. A collection is never null: a record
without one has an empty array. An operand of a class the attribute can never hold, a name that is
not one of an enum's constants and a date that is not a date are `invalid-operand` (§4.3).

**Absent and null.** A record can lack a member or hold `null` in it (§4.2), and a column has one
NULL for both. Answering `$exists` without knowing which one a NULL is would be approximating it,
which §2.1 does not allow, so a typed attribute says which, or declines `$exists`:

| Binding | NULL is | `$exists` | `$isNull: true` |
| --- | --- | --- | --- |
| (default) | null | declined: `unsupported-operator` | `IS NULL` |
| `.absentWhenNull("vaccinations.boosterDue")` | absent | `IS NOT NULL` | never TRUE |
| `.presence("microchip", "microchipRecorded")` | null when the `Boolean` beside it is true, absent otherwise | the flag | `IS NULL` where the flag is true |

`absentWhenNull` takes basic attributes, embeddables and associations; `presence`, basic
attributes. A path through an embeddable or an association that is null, or a position a list
does not have, reaches nothing (§3.4): `$exists` is FALSE there and every comparison UNKNOWN. A
collection is never null and always there, and so is an element of one, so `$exists` is answered
on both. `binding.declinedOperators(path)` says what a path declines. `binding.omitAbsent(json)` leaves absent members and flags out of an
entity as Jackson writes it, so that a response shows the record the filter was evaluated against;
the starter's endpoint does this.

**A JSON document.** `.document("doc")` names a `jsonb` attribute holding the record
(`@JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb")`). Every allowed path that is
not a typed attribute is read from it with PostgreSQL's `jsonb` operators, which keep missing and
null apart without configuration and compare structurally (§5.1). Typed attributes and a
document can be mixed: promote the paths you index to columns, and keep the rest in the document.

**Safety.** Every operand and every JSON path segment is a bound parameter (§7); a path is
checked against the allowlist, never escaped. The specification needs Hibernate ORM 7 and
PostgreSQL: it refuses to run on another database (its string order is `COLLATE "C"`, which is
§5.2's code point order, and its patterns are PostgreSQL's `LIKE`), and under
`hibernate.criteria.value_handling_mode=inline`, which would write operands into the SQL.

The conformance vectors of all four profiles pass through a document binding and a hybrid one,
and through a document binding that lists only the arrays and none of their elements' members.
A typed-only binding, with `absentWhenNull` on the members some records lack and a presence flag
on `microchip` (null in two records, absent in a third), passes the rest, and rejects with the
right problem the ones no typed attribute can hold: a field whose type differs between records,
and structural equality of an embeddable or a collection (see `ConformanceTest`). So does the same
binding listing only the arrays.

## Spring Boot

```xml
<dependency>
  <groupId>tech.openpredicate</groupId>
  <artifactId>openpredicate-spring-boot-starter</artifactId>
  <version>0.2.0</version>
</dependency>
```

or, with Gradle:

```kotlin
implementation("tech.openpredicate:openpredicate-spring-boot-starter:0.2.0")
```

Without Spring Boot, depend on `openpredicate-jpa`, or on `openpredicate-core` alone for parsing
and validation.

Declare a search resource: the entity, what a filter may name, and the resource's JSON Schema, from
which the filter schema and capability document are generated at startup.

```yaml
openpredicate:
  resources:
    pets:
      entity: com.example.Pet
      fields: [id, name, species, status, born, tags, shelter.*, vaccinations]
      exclude: [vaccinations.vetNotes]        # kept private where vaccinations would expose it (§3.5)
      attributes:
        "[city]": shelter.city                # a filter path mapped to another attribute
      absent-when-null: [species, born, vaccinations.boosterDue]   # NULL is a member the record lacks (§4.2)
      presence:
        "[microchip]": microchipRecorded      # a Boolean beside it says whether the member is there
      resource-schema: classpath:pet.schema.json
      endpoint:
        path: /pets/search                    # opt-in; without a path there is no endpoint
```

Then either use the argument resolver in your own controller, with your own response shape:

```java
@PostMapping("/pets/search")
Page<PetView> search(@OpenPredicateFilter Specification<Pet> filter, Pageable page) {
    return pets.findAll(filter, page).map(PetView::of);   // pets: JpaSpecificationExecutor<Pet>
}
```

or let the endpoint serve it. Either way the body is `{"filter": …}`, parsed strictly and validated
before it is compiled, and a rejection is a 400 `application/problem+json` with the §8 condition's
`type`, a `pointer` at the clause, and `queryableFields`, `acceptedOperators` or `accepted` where
they help.

The endpoint, when a resource declares a path:

| Request | Response |
| --- | --- |
| `POST /pets/search?page=0&size=20&sort=name` | `{"data": [...], "page": {...}}`, with a `describedby` link, which a 400 carries too |
| `GET /pets/capabilities` | the §2.2 capability document, with an `ETag`. A matching `If-None-Match` gets a 304 |
| `GET /pets/filter-schema` | the generated filter schema |

SPEC.md §2.2 makes the capability document optional: a resource without one still answers every
rejection with what to write instead (§8), and `GET /pets/capabilities` is then a 404. Where there
is one, §2.2 says where it SHOULD be: at the collection's path with `/capabilities` appended. The
collection is the endpoint path without a trailing `/search`. 0.1.0 served both documents under the
endpoint path, at `/pets/search/capabilities` and `/pets/search/filter-schema`. Those paths still
answer, and will go before 1.0.

The filter schema and the capability document say what the resource schema allows; the binding
may accept less. What it declines on a path it exposes (`$exists` on a column that cannot tell
absent from null, what would compare a private member) is left out of that path in both, and a
profile holding it is left out of `profiles`, which lists only what is implemented in full (§2.1).
Declare `absent-when-null` or `presence` for each optional field to keep `core` there.

It is cautious by default:
- **Responses are projected.** Each record carries `id` and the first segment of each allowlisted
  path, and nothing else, so a field the binding keeps private isn't returned (`response-fields`
  overrides this). A member the binding stores as absent is left out, and a null shown as `null`.
- **Sorting is allowlisted too.** Only fields that map to a single attribute can be sorted on;
  sorting by any other attribute would leak its order one comparison at a time. Any other is
  `unknown-field` with `"parameter": "sort"`, since the parameter is not in the body a `pointer`
  points into, and `queryableFields` listing the fields that can be sorted on.
- **A missing filter is no restriction; `{"filter": {}}` is `malformed-query`,** as the grammar says.

For full control over the binding, declare the resource as a bean instead:

```java
@Bean
SearchResource<Pet> pets(@Value("classpath:pet.schema.json") Resource schema) {
    return SearchResource.builder("pets", Pet.class)
            .binding(b -> b.fields("name", "status", "tags").field("city", "shelter.city").document("extra"))
            .resourceSchema(schema)
            .endpoint("/pets/search")
            .build();
}
```

## Development

Java 17 or later. The `openpredicate-jpa` tests run against PostgreSQL in Docker, through
Testcontainers. The tests read the specification's fixtures from a checkout of
[OpenPredicate/open-predicate](https://github.com/OpenPredicate/open-predicate), at
`$OPENPREDICATE_SPEC` or `../open-predicate`.

```bash
git clone https://github.com/OpenPredicate/open-predicate ../open-predicate
./mvnw verify
```

`DifferentialTest` runs that checkout's `tools/generate-filter-schema.mjs` under Node (20.10 or
later, on the PATH or at `$NODE`) and compares its output with the port's over a corpus of about
two thousand resource schemas and option sets. Without Node it is skipped locally; on CI it fails.
