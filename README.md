# OpenPredicate for Java

[OpenPredicate](https://openpredicate.tech) for Java and Spring: validate a filter, and compile it to
a Spring Data JPA `Specification<T>` with every operand bound as a parameter.

**Status: in development, not yet on Maven Central.** The specification is the authority: where
this library and SPEC.md disagree, SPEC.md is right, and the disagreement is a bug here.

## Modules

| Module | What it is |
| --- | --- |
| `openpredicate-core` | Strict parsing (§2.3), two-stage validation with the §7 limits, the five §8 problems, and the per-resource filter-schema generator. Jackson 3 and a JSON Schema validator; no framework. |
| `openpredicate-jpa` | Compiles a validated filter to a Spring Data JPA `Specification<T>`, over typed entity attributes and a PostgreSQL `jsonb` document. Hibernate ORM 7, PostgreSQL. |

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
                "vaccinations", "vaccinations.vaccine", "vaccinations.boosterDue")
        .field("chip", "microchip")                   // a filter path stored under another attribute
        .build();                                     // checked against the entity: a typo fails here

JsonNode body = StrictJson.parse(requestBody);
validator.check(body.get("filter"));
Specification<Pet> spec = OpenPredicateSpecifications.compile(body.get("filter"), pets);  // throws Problem
Page<Pet> page = repository.findAll(spec, PageRequest.of(0, 20, Sort.by("name")));
```

`compile` checks the filter against the binding and the entity's annotations, so a `Problem`
(`unknown-field`, `unsupported-operator`, `invalid-operand`) comes from `compile`, not from inside
the query. `Options.builder().profiles(Set.of("core", "strings")).pointerPrefix("/filter").build()`
narrows the profiles; an operator outside them is `unsupported-operator`, never dropped. The
compiler implements `core`, `strings`, `ranges` and `collections` in full.

**Typed attributes.** A path whose first key is a persistent attribute is read from the entity:
basic attributes, embeddables and associations to one entity (left joins), lists with an
`@OrderColumn` by index (`tags[0]`), and `@ElementCollection`, `@OneToMany` and `@ManyToMany`
collections for `$some`, `$every`, `$hasAll` and `$size`, each quantifier its own correlated
`EXISTS` (§5.9). `String` and enums (by `name()`) are strings; `LocalDate`, `OffsetDateTime` and
`Instant` are RFC 3339 strings, parsed into the attribute's type and compared chronologically;
the numeric types are numbers; `Boolean` is a boolean. A column stores absent and null alike, so
a typed attribute **reports NULL as null** (§4.2): `$isNull` is `IS NULL`, and `$exists` is
rejected as `unsupported-operator`. A collection is never null: a record without one has an empty
array. An operand of a class the attribute can never hold, a name that is not one of an enum's
constants and a date that is not a date are `invalid-operand` (§4.3).

**A JSON document.** `.document("doc")` names a `jsonb` attribute holding the record
(`@JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb")`). Every allowed path that is
not a typed attribute is read from it with PostgreSQL's `jsonb` operators, which keep missing and
null apart, compare structurally (§5.1), and let `$exists` be answered. Typed attributes and a
document can be mixed: promote the paths you index to columns, and keep the rest in the document.

**Safety.** Every operand and every JSON path segment is a bound parameter (§7); a path is
checked against the allowlist, never escaped. The specification needs Hibernate ORM 7 and
PostgreSQL: it refuses to run on another database (its string order is `COLLATE "C"`, which is
§5.2's code point order, and its patterns are PostgreSQL's `LIKE`), and under
`hibernate.criteria.value_handling_mode=inline`, which would write operands into the SQL.

The conformance vectors of all four profiles pass through a document binding and a hybrid one.
A typed-only binding passes the rest, and rejects the ones it cannot answer with the right
problem: `$exists`, a field whose type differs between records, and structural equality of an
embeddable or a collection (see `ConformanceTest`).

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
