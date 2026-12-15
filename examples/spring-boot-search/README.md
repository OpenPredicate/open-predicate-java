# Example: a Spring Boot search API

A Spring Boot application whose search API over the specification's eight example pets, stored in
PostgreSQL, is declared in `application.yaml`. No controller is written for it:
`openpredicate-spring-boot-starter` serves

| Endpoint | What it is |
| --- | --- |
| `POST /pets/search` | `{"filter": …}` in the body; Spring Data's `page`, `size` and `sort` in the query |
| `GET /pets/capabilities` | the §2.2 capability document, generated from `pet.schema.json` |
| `GET /pets/filter-schema` | the generated filter schema: the fields, the operators each takes, the values it accepts |

and `PetStatsController` adds one endpoint of the application's own, `POST /pets/stats`, which
takes the same filter through `@OpenPredicateFilter` and answers in its own shape.

It is an example: it is built and tested with the rest of the repository, and never installed or
published (`maven.install.skip` and `maven.deploy.skip` are set in its pom).

## Run it

With Docker running, PostgreSQL comes from Testcontainers:

```bash
./mvnw -pl examples/spring-boot-search -am install -DskipTests   # the library modules, into ~/.m2
./mvnw -pl examples/spring-boot-search spring-boot:test-run
```

Or against a PostgreSQL of your own. The defaults are `jdbc:postgresql://localhost:5432/pets`,
user `pets`, password `pets`; the tables are created and seeded at startup and dropped at shutdown.

```bash
PETS_DATABASE_URL=jdbc:postgresql://localhost:5432/pets PETS_DATABASE_USERNAME=pets PETS_DATABASE_PASSWORD=pets \
  ./mvnw -pl examples/spring-boot-search spring-boot:run
```

## Try it

```bash
# Available cats and dogs born since 2019, by name
curl -s 'localhost:8080/pets/search?sort=name' -H 'Content-Type: application/json' -d '{"filter":
  {"$and": [{"status": "available"}, {"species": {"$in": ["cat", "dog"]}}, {"born": {"$gte": "2019-01-01"}}]}}'
```

```json
{"data": [{"id": "3f2a6c18-…", "name": "Ada", "species": "cat", "status": "available", "born": "2020-03-01", …},
          {"id": "b1c2d3e4-…", "name": "Juno", "species": "dog", …}],
 "page": {"number": 0, "size": 20, "totalElements": 2, "totalPages": 1}}
```

```bash
# One vaccination that is rabies with its booster due before 2026, not two that each do half
curl -s 'localhost:8080/pets/search?sort=name' -H 'Content-Type: application/json' -d '{"filter":
  {"vaccinations": {"$some": {"vaccine": "rabies", "boosterDue": {"$lt": "2026-01-01"}}}}}'

# The heaviest three
curl -s 'localhost:8080/pets/search?sort=weightKg,desc&size=3' -H 'Content-Type: application/json' -d '{}'

# How many pets in Athens, and of which species: the application's own endpoint, the same filter
curl -s localhost:8080/pets/stats -H 'Content-Type: application/json' -d '{"filter": {"shelter.city": "Athens"}}'
# {"count":3,"bySpecies":{"cat":1,"dog":2}}

# What a client may ask for
curl -s localhost:8080/pets/capabilities
curl -s localhost:8080/pets/filter-schema
```

A filter the API cannot answer is a 400 `application/problem+json` naming the §8 condition and the
clause, with what would have been accepted:

```bash
curl -s localhost:8080/pets/search -H 'Content-Type: application/json' -d '{"filter": {"status": "Available"}}'
```

```json
{"type": "https://openpredicate.tech/problems/invalid-operand", "title": "Invalid operand", "status": 400,
 "detail": "/status must be one of: \"available\", \"pending\", \"sold\".", "pointer": "/filter/status",
 "accepted": ["available", "pending", "sold"]}
```

## What the configuration does

```yaml
openpredicate:
  resources:
    pets:
      entity: tech.openpredicate.examples.search.Pet
      fields: [id, name, species, status, born, weightKg, neutered, microchip, tags, shelter.*, vaccinations.*]
      absent-when-null: [species, born, weightKg, neutered, shelter, shelter.name, shelter.city, shelter.capacity,
                         vaccinations.boosterDue]
      presence:
        "[microchip]": microchipRecorded
      resource-schema: classpath:pet.schema.json
      max-clauses: 50
      endpoint:
        path: /pets/search
```

- **`fields` is the allowlist.** A filter, a sort and a response name nothing else.
  `internalNotes` is a column of the entity, and is not there: filtering on it is
  `unknown-field`, sorting by it is too, and no response carries it. `shelter.*` exposes an
  embeddable whole. A collection exposes its elements' members inside a quantifier (§3.5), so
  `vaccinations` alone would do; `vaccinations.*` also lets a filter name `vaccinations[0].vaccine`.
  A member to keep private goes under `exclude`, and the collection then declines `$some`, `$eq`
  and the other operators that would compare it.
- **`resource-schema` generates the filter schema and the capability document** at startup, from
  the resource's own JSON Schema. A filter is validated against the published grammar, the limits,
  and then that schema, so `{"status": "Available"}` is rejected before any SQL is written.
- **`absent-when-null` and `presence` say what a NULL means** (§4.2). A column has one NULL for
  two states, and one that says neither is answered as null and declines `$exists`, which it could
  only guess at; the capability document then leaves `$exists` off that field, and `core` off its
  `profiles`. `pet.schema.json` has none of the listed fields null, so their NULL is a member the
  record does not have. `boosterDue` is NULL when a vaccination has no booster, so `$exists: false`
  matches it. A pet's `microchip` is NULL both when it has none and when none was recorded, so a Boolean
  column beside it, `microchipRecorded`, tells them apart: `{"microchip": null}` is Otto and Rex,
  and `{"microchip": {"$exists": false}}` is Juno. The response shows each record as the filter
  saw it: Otto's `microchip` is `null`, and Juno's is not there.
- **`max-clauses`** tightens one of the §7 limits for this resource.

## Where the files come from

| File | Source |
| --- | --- |
| `src/main/resources/pet.schema.json` | the specification's `examples/pet.schema.json`, copied verbatim; a test fails if they drift apart |
| `src/main/resources/pets.json` | the eight pets of the specification's `examples/mcp-server/pets.mjs` |
| `Pet`, `Shelter`, `Vaccination`, `PetRepository` | the same as `examples/spring-ai-mcp`'s |

`PetsApiTest` drives the running application over HTTP and checks every answer above.
