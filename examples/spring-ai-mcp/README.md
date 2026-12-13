# Example: a Spring AI MCP server whose search tool takes a filter

A Spring Boot application with one MCP tool, `search_pets(filter, limit)`, whose `filter` argument
is an OpenPredicate filter over the eight pets of the specification's examples, stored in
PostgreSQL. The Java counterpart of the specification's
[`examples/mcp-server`](https://github.com/OpenPredicate/open-predicate/tree/main/examples/mcp-server)
and of open-predicate-python's `examples/fastmcp`: the same tool, the same pets, the same
generated schema, the same answers.

It is an example: it is built and tested with the rest of the repository, and never installed or
published (`maven.install.skip` and `maven.deploy.skip` are set in its pom).

## Run it

With Docker running, PostgreSQL comes from Testcontainers:

```bash
./mvnw -pl examples/spring-ai-mcp -am install -DskipTests   # the library modules, into ~/.m2
./mvnw -pl examples/spring-ai-mcp spring-boot:test-run
```

Or against a PostgreSQL of your own. The defaults are `jdbc:postgresql://localhost:5432/pets`,
user `pets`, password `pets`; the tables are created and seeded at startup and dropped at shutdown.

```bash
PETS_DATABASE_URL=jdbc:postgresql://localhost:5432/pets PETS_DATABASE_USERNAME=pets PETS_DATABASE_PASSWORD=pets \
  ./mvnw -pl examples/spring-ai-mcp spring-boot:run
```

The server speaks MCP's Streamable HTTP transport at `http://localhost:8080/mcp`. Point a client
at it:

```bash
claude mcp add --transport http pets http://localhost:8080/mcp     # Claude Code
npx @modelcontextprotocol/inspector                                # then connect to the URL, transport "Streamable HTTP"
```

## What a client sees

`tools/list` shows one tool. Its input schema is

```json
{"type": "object",
 "properties": {"filter": <the generated pet filter schema, verbatim>,
                "limit": {"type": "integer", "minimum": 1, "maximum": 50, "default": 20}},
 "required": ["filter"],
 "additionalProperties": false}
```

A matching call returns `{"data": [...]}`, sorted by name, as structured content and as text. A
rejected filter returns `isError: true` with the §8 problem as its text:

```json
{"type": "https://openpredicate.tech/problems/invalid-operand", "title": "Invalid operand", "status": 400,
 "detail": "/status must be one of: \"available\", \"pending\", \"sold\".", "pointer": "/filter/status",
 "accepted": ["available", "pending", "sold"]}
```

## Four things it gets right

**The generated schema is the tool's `inputSchema.properties.filter`, verbatim, `$id` included.**
The filter schema refers to itself, `{"$ref": "#"}` for nested filters and `#/$defs/…` for each
field's domain, and those resolve against the nearest `$id`. A schema derived from a method's
parameter types, as `@Tool` and `@McpTool` do, cannot express it, so the tool is registered as a
`McpServerFeatures.SyncToolSpecification` built from an explicit `McpSchema.Tool`.

**A rejection is a result with `isError: true`, not an exception.** An exception from a tool
handler becomes a JSON-RPC error, which the client handles and the model never sees.

**The server validates.** Nothing obliges a client to check arguments against the schema it was
given. The tool runs the resource's `FilterValidator`, then compiles with
`OpenPredicateSpecifications`. The MCP SDK would validate the arguments against the input schema
itself, but it answers a failure with a JSON Schema error dump, not a §8 problem, so that
validation is turned off (`validateToolInputs(false)`, in a `McpServerCustomizer`) and the tool's
own takes its place.

**A null in the arguments stays null.** Spring AI reads MCP requests with a mapper that leaves
out nulls inside maps as well as null fields, so `{"microchip": null, "species": "dog"}` would
reach the tool as `{"species": "dog"}`: a broader filter, and no error to say so. The example
changes Spring AI's `mcpServerJsonMapper`, in a `BeanPostProcessor`, so that a map keeps its nulls.

`SearchPetsToolTest` drives the server over HTTP with the MCP Java SDK's client and checks all
four: the schema, the two matching calls and four rejections of open-predicate-python's demo, and
that `internalNotes` is never returned.

## Where the files come from

| File | Source |
| --- | --- |
| `src/main/resources/pet.schema.json` | the specification's `examples/pet.schema.json`, copied verbatim; a test fails if they drift apart |
| `src/main/resources/pets.json` | the eight pets of the specification's `examples/mcp-server/pets.mjs` |
| `Pet`, `Shelter`, `Vaccination`, `PetRepository` | the starter's test application |

The filter schema is generated from `pet.schema.json` at startup, with the `$id` of the
specification's `examples/pet.open-predicate.config.json`, and so is the specification's
`examples/pet.filter.json`; a test checks that too.
