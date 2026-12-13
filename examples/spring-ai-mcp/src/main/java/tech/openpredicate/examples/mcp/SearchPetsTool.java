package tech.openpredicate.examples.mcp;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tech.openpredicate.jpa.OpenPredicateSpecifications;
import tech.openpredicate.jpa.Options;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code search_pets(filter, limit)}. Three things make it work, and each is a place an MCP
 * integration goes wrong:
 *
 * <ol>
 *   <li><b>The generated filter schema is {@code inputSchema.properties.filter} verbatim,</b>
 *       {@code $id} included, so its {@code "$ref": "#"} and {@code #/$defs/…} resolve against it
 *       and not against the tool schema's root. A schema derived from a method signature or an
 *       annotated type cannot say any of that, so the tool is registered with an explicit one.
 *   <li><b>A rejected filter is a result with {@code isError: true}</b> carrying the §8 problem as
 *       JSON, so the model reads which condition applies and where. An exception would become a
 *       JSON-RPC error, which the client handles and the model never sees.
 *   <li><b>The server validates.</b> Nothing obliges a client to check arguments against the
 *       schema it was given, so every filter goes through the resource's validator before it is
 *       compiled.
 * </ol>
 */
@Component
public class SearchPetsTool {

    static final String NAME = "search_pets";

    static final String DESCRIPTION = "Search the pets. `filter` is an OpenPredicate filter (https://openpredicate.tech/llms.txt): "
            + "its schema lists the queryable fields, the operators each takes, and the values it accepts. "
            + "A rejected filter returns the problem, with a JSON Pointer at the clause to fix.";

    static final int DEFAULT_LIMIT = 20;
    static final int MAX_LIMIT = 50;

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final SearchResource<Pet> pets;
    private final PetRepository repository;
    private final TransactionTemplate transactions;
    private final JsonMapper mapper;
    private final Options compileOptions;

    public SearchPetsTool(SearchResource<Pet> pets, PetRepository repository, PlatformTransactionManager transactions,
            JsonMapper mapper) {
        this.pets = pets;
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactions);
        this.transactions.setReadOnly(true);
        this.mapper = mapper;
        this.compileOptions = Options.builder().pointerPrefix("/" + pets.filterMember()).build();
    }

    /** The tool as {@code tools/list} shows it. */
    public Tool definition() {
        JsonNode filterSchema = pets.filterSchema().orElseThrow(() -> new IllegalStateException("the pets resource has no filter schema"));
        ObjectNode limit = mapper.createObjectNode()
                .put("type", "integer").put("minimum", 1).put("maximum", MAX_LIMIT).put("default", DEFAULT_LIMIT);
        ObjectNode properties = mapper.createObjectNode();
        properties.set("filter", filterSchema);                   // verbatim, $id and all
        properties.set("limit", limit);
        ObjectNode inputSchema = mapper.createObjectNode().put("type", "object");
        inputSchema.set("properties", properties);
        inputSchema.set("required", mapper.createArrayNode().add("filter"));
        inputSchema.put("additionalProperties", false);

        ObjectNode data = mapper.createObjectNode().put("type", "array");
        data.set("items", mapper.createObjectNode().put("type", "object"));
        ObjectNode outputSchema = mapper.createObjectNode().put("type", "object");
        outputSchema.set("properties", mapper.createObjectNode().set("data", data));
        outputSchema.set("required", mapper.createArrayNode().add("data"));

        return Tool.builder()
                .name(NAME)
                .title("Search pets")
                .description(DESCRIPTION)
                .inputSchema(mapper.convertValue(inputSchema, MAP))
                .outputSchema(mapper.convertValue(outputSchema, MAP))
                .build();
    }

    /** {@code tools/call}: validate, compile, run, project. Every rejection is an {@code isError} result. */
    public CallToolResult call(McpSyncServerExchange exchange, CallToolRequest request) {
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        try {
            int limit = limit(arguments);
            JsonNode filter = filter(arguments);
            pets.validator().check(filter);
            Specification<Pet> spec = OpenPredicateSpecifications.compile(filter, pets.binding(), compileOptions);
            return found(transactions.execute(status -> {
                ArrayNode data = mapper.createArrayNode();
                for (Pet pet : repository.findAll(spec, PageRequest.of(0, limit, Sort.by("name")))) {
                    data.add(project(mapper.valueToTree(pet)));
                }
                return data;
            }));
        } catch (Problem problem) {
            return rejected(problem);
        }
    }

    private JsonNode filter(Map<String, Object> arguments) {
        for (String name : arguments.keySet()) {
            if (!name.equals("filter") && !name.equals("limit")) {
                throw new Problem(Condition.MALFORMED_QUERY,
                        NAME + " takes `filter` and `limit`; \"" + name + "\" is not one of them.", "/" + escape(name));
            }
        }
        Object filter = arguments.get("filter");
        if (filter == null) {
            throw new Problem(Condition.MALFORMED_QUERY, "`filter` is required.", "/filter");
        }
        return mapper.valueToTree(filter);
    }

    private int limit(Map<String, Object> arguments) {
        if (!arguments.containsKey("limit")) {
            return DEFAULT_LIMIT;
        }
        JsonNode limit = mapper.valueToTree(arguments.get("limit"));
        if (!limit.isNumber() || !limit.canConvertToExactIntegral() || limit.asDouble() < 1 || limit.asDouble() > MAX_LIMIT) {
            throw new Problem(Condition.MALFORMED_QUERY, "`limit` must be an integer from 1 to " + MAX_LIMIT + ".", "/limit");
        }
        return limit.asInt();
    }

    /**
     * {@code id} and the first segment of each allowlisted path: what a client may filter on, and
     * nothing else. A null is shown as null and an absent member not at all, as the filter saw them.
     */
    private JsonNode project(JsonNode record) {
        pets.binding().omitAbsent(record);
        ObjectNode out = mapper.createObjectNode();
        for (String field : pets.responseFields()) {
            JsonNode value = record.get(field);
            if (value != null) {
                out.set(field, value);
            }
        }
        return out;
    }

    private CallToolResult found(ArrayNode data) {
        ObjectNode result = mapper.createObjectNode();
        result.set("data", data);
        return CallToolResult.builder()
                .addTextContent(mapper.writeValueAsString(result))
                .structuredContent(mapper.convertValue(result, MAP))
                .isError(false)
                .build();
    }

    private CallToolResult rejected(Problem problem) {
        return CallToolResult.builder()
                .addTextContent(mapper.writeValueAsString(problem.toMap()))
                .isError(true)
                .build();
    }

    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
