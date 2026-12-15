package tech.openpredicate.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static tech.openpredicate.schema.Schemas.json;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.openpredicate.Grammar;
import tech.openpredicate.Spec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * tests/generator.test.mjs, case for case, against the port. The CLI's own cases (the symlinked
 * bin, flag-over-config precedence) have no counterpart here; {@link FilterSchemaOptions#fromJson}
 * stands in for {@code --config}.
 */
class FilterSchemaGeneratorTest {

    static final JsonNode GRAMMAR = Grammar.schema();
    static final JsonNode PET = Spec.json("examples", "pet.schema.json");
    static final String PET_ID = "https://api.example.com/schemas/pet.filter.json";
    static final FilterSchemaGenerator.Result GENERATED = generate(PET, FilterSchemaOptions.builder().id(PET_ID));
    static final Schema VALIDATE = Schemas.compile(GENERATED.schema());

    static final JsonNode RECURSIVE_RESOURCE = json("""
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "$id": "https://example.com/node.json",
              "title": "Node",
              "type": "object",
              "required": ["id"],
              "properties": {
                "id": { "type": "string" },
                "parent": { "$ref": "#" },
                "children": { "type": "array", "items": { "$ref": "#" } }
              }
            }""");

    static FilterSchemaGenerator.Result generate(JsonNode resource, FilterSchemaOptions.Builder options) {
        return FilterSchemaGenerator.generateFilterSchema(resource, options.build());
    }

    static FilterSchemaGenerator.Result pet(FilterSchemaOptions.Builder options) {
        return generate(PET, options);
    }

    static FilterSchemaOptions.Builder with() {
        return FilterSchemaOptions.builder();
    }

    static List<String> fieldPaths(JsonNode schema) {
        List<String> out = new ArrayList<>();
        schema.get("properties").propertyNames().forEach(k -> {
            if (!k.startsWith("$")) {
                out.add(k);
            }
        });
        return out;
    }

    static List<String> sorted(Collection<String> names) {
        return names.stream().sorted().toList();
    }

    /** The constraint object one path resolves to, whichever form the property takes. */
    static JsonNode constraintOf(JsonNode schema, String path) {
        return deref(schema, schema.get("properties").get(path));
    }

    /** The definition a property points at: its {@code $ref}, or the {@code then} of its shorthand {@code if}. */
    static JsonNode deref(JsonNode schema, JsonNode node) {
        JsonNode ref = node.has("$ref") ? node.get("$ref") : node.get("then").get("$ref");
        return schema.get("$defs").get(ref.stringValue().replace("#/$defs/", ""));
    }

    /**
     * The constraint object a capability document's entry describes: a record path's, or, for an
     * entry {@code within} an array, the member's inside that array's element filter (SPEC §3.5).
     */
    static JsonNode constraintFor(JsonNode schema, JsonNode capabilities, String name) {
        JsonNode within = capabilities.get("fields").get(name).get("within");
        if (within == null) {
            return constraintOf(schema, name);
        }
        JsonNode array = constraintFor(schema, capabilities, within.stringValue());
        JsonNode quantifier = array.get("properties").has("$some") ? array.get("properties").get("$some") : array.get("properties").get("$every");
        JsonNode element = deref(schema, quantifier);
        return deref(schema, element.get("properties").get(name.substring(within.stringValue().length() + 1)));
    }

    static List<String> operators(JsonNode constraint) {
        return List.copyOf(constraint.get("properties").propertyNames());
    }

    static boolean mentions(JsonNode schema, String op) {
        return FilterSchemaGenerator.toJson(schema).contains("\"" + op + "\"");
    }

    static boolean accepts(Schema schema, String filter) {
        return schema.validate(json(filter)).isEmpty();
    }

    @Test
    void theGeneratedSchemaIsAValid202012Schema() {
        assertEquals(List.of(), Schemas.metaErrors(GENERATED.schema()));
    }

    @Test
    void generationIsDeterministic() {
        FilterSchemaGenerator.Result again = pet(with().id(PET_ID));
        assertEquals(FilterSchemaGenerator.toJson(GENERATED.schema()), FilterSchemaGenerator.toJson(again.schema()));
    }

    @Test
    void theCommittedExampleOutputsAreWhatTheApiGenerates() {
        assertEquals(Spec.json("examples", "pet.filter.json"), GENERATED.schema());
        assertEquals(Spec.json("examples", "pet.capabilities.json"), GENERATED.capabilities());
    }

    @Test
    void noWarningsForAWellTypedResourceSchema() {
        assertEquals(List.of(), GENERATED.warnings());
    }

    static Stream<Arguments> accepted() {
        return Stream.of(
                Arguments.of("scalar shorthand on a closed domain", "{\"status\": \"available\"}"),
                Arguments.of("explicit equality", "{\"status\": {\"$eq\": \"sold\"}}"),
                Arguments.of("set membership over the domain", "{\"species\": {\"$in\": [\"cat\", \"dog\"]}}"),
                Arguments.of("date ordering", "{\"born\": {\"$gte\": \"2020-01-01\"}}"),
                Arguments.of("inclusive range on a number", "{\"weightKg\": {\"$between\": [2, 8]}}"),
                Arguments.of("array membership, quantified", "{\"tags\": {\"$some\": {\"$in\": [\"rescue\", \"senior\"]}}}"),
                Arguments.of("operand-side quantifier", "{\"tags\": {\"$hasAll\": [\"rescue\", \"senior\"]}}"),
                Arguments.of("array length", "{\"tags\": {\"$size\": {\"$gte\": 1}}}"),
                Arguments.of("existential condition over an array of scalars", "{\"tags\": {\"$some\": {\"$startsWith\": \"adopt-\"}}}"),
                Arguments.of("universal condition over an array of scalars", "{\"tags\": {\"$every\": {\"$startsWith\": \"adopt-\"}}}"),
                Arguments.of("existential condition over an array of objects",
                        "{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\", \"administeredAt\": {\"$gt\": \"2024-01-01T00:00:00Z\"}}}}"),
                Arguments.of("universal condition over an array of objects", "{\"vaccinations\": {\"$every\": {\"vaccine\": \"rabies\"}}}"),
                Arguments.of("nested object path", "{\"shelter.city\": {\"$ilike\": \"%amsterdam%\"}}"),
                Arguments.of("null handling spelled out", "{\"$or\": [{\"microchip\": {\"$ne\": \"X\"}}, {\"microchip\": {\"$isNull\": true}}]}"),
                Arguments.of("null handling as a modifier", "{\"microchip\": {\"$ne\": \"X\", \"$unknownAs\": true}}"),
                Arguments.of("presence of an optional object", "{\"shelter\": {\"$exists\": true}}"),
                Arguments.of("nested logic", """
                        {"$and": [{"status": "available"},
                          {"$or": [{"species": {"$in": ["cat", "dog"]}}, {"tags": {"$some": {"$in": ["rescue"]}}}]},
                          {"$not": {"neutered": false}}]}"""));
    }

    @ParameterizedTest(name = "accepts: {0}")
    @MethodSource("accepted")
    void accepts(String name, String filter) {
        assertEquals(List.of(), VALIDATE.validate(json(filter)));
        // Narrowing, on the cases README shows: each of these is legal OpenPredicate too.
        assertEquals(List.of(), Schemas.GRAMMAR.validate(json(filter)));
    }

    @Test
    void aModifierCannotStandAloneInAGeneratedConstraintObject() {
        for (String filter : List.of(
                "{\"microchip\": {\"$unknownAs\": false}}",
                "{\"microchip\": {\"$unknownAs\": true}}",
                "{\"microchip\": {\"$not\": {\"$unknownAs\": true}}}",
                "{\"shelter\": {\"$unknownAs\": true}}",
                "{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$unknownAs\": true}}}}")) {
            assertFalse(accepts(VALIDATE, filter), "expected rejection: " + filter);
            assertFalse(accepts(Schemas.GRAMMAR, filter), "expected the grammar to reject it too: " + filter);
        }
        assertTrue(accepts(VALIDATE, "{\"microchip\": {\"$ne\": \"X\", \"$unknownAs\": true}}"));
    }

    @Test
    void noInstanceConstrainingKeywordOfThePublishedConstraintObjectIsDropped() {
        JsonNode source = GRAMMAR.get("$defs").get("ConstraintObject");
        Set<String> annotations = Set.of("title", "description", "examples", "$comment", "properties");
        Set<String> handled = Set.of("type", "minProperties", "additionalProperties", "dependentSchemas", "dependentRequired");
        Set<String> constraining = new HashSet<>(source.propertyNames());
        constraining.removeAll(annotations);
        assertEquals(sorted(handled), sorted(constraining), "an instance-constraining keyword of $defs/ConstraintObject has no rule here");

        JsonNode withFlags = pet(with().profiles("core", "strings", "ranges", "collections", "regex")).schema();
        List<JsonNode> constraints = new ArrayList<>();
        for (JsonNode schema : List.of(GENERATED.schema(), withFlags)) {
            for (JsonNode def : schema.get("$defs")) {
                Collection<String> names = def.has("properties") ? def.get("properties").propertyNames() : List.of();
                if (!names.isEmpty() && names.stream().allMatch(n -> n.startsWith("$")) && !names.contains("$and")) {
                    constraints.add(def);
                }
            }
        }
        assertTrue(constraints.size() > 10, "expected the pet schema to yield constraint objects, got " + constraints.size());
        assertTrue(constraints.stream().anyMatch(c -> c.get("properties").has("$flags")), "no constraint object offering $flags was checked");
        assertTrue(constraints.stream().anyMatch(c -> c.get("properties").has("$unknownAs")), "no constraint object offering $unknownAs was checked");

        for (JsonNode c : constraints) {
            String title = c.get("title").stringValue();
            assertEquals("object", c.get("type").stringValue(), title);
            assertTrue(c.get("minProperties").intValue() >= source.get("minProperties").intValue(), title);
            assertFalse(c.get("additionalProperties").booleanValue(), title);
            for (String keyword : List.of("dependentSchemas", "dependentRequired")) {
                for (Map.Entry<String, JsonNode> rule : source.get(keyword).properties()) {
                    if (!c.get("properties").has(rule.getKey())) {
                        continue;
                    }
                    JsonNode expected = rule.getValue().deepCopy();
                    if (expected.isObject()) {
                        ((ObjectNode) expected).remove("$comment");
                    }
                    assertEquals(expected, c.path(keyword).get(rule.getKey()), title + ": " + keyword + "." + rule.getKey());
                }
            }
        }
    }

    static Stream<Arguments> rejected() {
        return Stream.of(
                // The three valid-but-wrong filters from README §"Exposing search to an agent".
                Arguments.of("value outside a closed domain", "{\"status\": \"Available\"}", "anyOf"),
                Arguments.of("$in used as array membership", "{\"tags\": {\"$in\": [\"urgent\"]}}", "additionalProperties"),
                Arguments.of("wrong operand type for an ordered field", "{\"born\": {\"$gte\": 2020}}", "type"),
                // Field-set and operator-set narrowing.
                Arguments.of("unknown field", "{\"birthDate\": \"2020-01-01\"}", "additionalProperties"),
                Arguments.of("unknown field nested in $or", "{\"$or\": [{\"status\": \"sold\"}, {\"nickname\": \"Rex\"}]}", "additionalProperties"),
                Arguments.of("field excluded by x-open-predicate", "{\"internalNotes\": {\"$contains\": \"vet\"}}", "additionalProperties"),
                Arguments.of("operator outside the advertised profiles", "{\"name\": {\"$regex\": \"^Fi\"}}", "additionalProperties"),
                Arguments.of("ordering on an unordered string", "{\"name\": {\"$gt\": \"M\"}}", "additionalProperties"),
                Arguments.of("pattern matching on a closed domain", "{\"species\": {\"$like\": \"ca%\"}}", "additionalProperties"),
                Arguments.of("$exists on an always-present field", "{\"status\": {\"$exists\": true}}", "additionalProperties"),
                Arguments.of("$isNull on a non-nullable field", "{\"name\": {\"$isNull\": true}}", "additionalProperties"),
                Arguments.of("numeric bound outside the field's range", "{\"weightKg\": 500}", "maximum"),
                Arguments.of("unknown path inside $some", "{\"vaccinations\": {\"$some\": {\"brand\": \"x\"}}}", "additionalProperties"),
                Arguments.of("$unknownAs on a field that can never be UNKNOWN", "{\"name\": {\"$eq\": \"Fido\", \"$unknownAs\": true}}", "additionalProperties"));
    }

    @ParameterizedTest(name = "rejects: {0}")
    @MethodSource("rejected")
    void rejects(String name, String filter, String keyword) {
        List<Error> errors = VALIDATE.validate(json(filter));
        assertFalse(errors.isEmpty(), "expected rejection");
        List<String> keywords = errors.stream().map(Error::getKeyword).distinct().toList();
        if (keyword.equals("anyOf")) {
            // ajv names the anyOf; networknt reports it through its branches. Either way the
            // operand is what failed, not the member set.
            assertFalse(keywords.contains("additionalProperties"), "expected an operand error, got: " + keywords);
            assertTrue(keywords.stream().anyMatch(Set.of("type", "const", "enum", "maximum", "format")::contains), "got: " + keywords);
        } else {
            assertTrue(keywords.contains(keyword), "expected a '" + keyword + "' error, got: " + keywords);
        }
        // If the published grammar already caught these, per-field typing would buy nothing.
        assertEquals(List.of(), Schemas.GRAMMAR.validate(json(filter)), "rejected by the grammar too");
    }

    @Test
    void profilesTrimTheOperatorSet() {
        JsonNode schema = pet(with().profiles("core")).schema();
        for (String op : List.of("$like", "$ilike", "$contains", "$between", "$hasAll", "$size", "$some", "$every", "$regex")) {
            assertFalse(mentions(schema, op), op + " should not survive a core-only generation");
        }
        for (String op : List.of("$eq", "$in", "$gte", "$and")) {
            assertTrue(mentions(schema, op), op + " is core and must survive");
        }
    }

    @Test
    void anUnknownProfileIsRefusedRatherThanSilentlyDropped() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().profiles("core", "geo"))).getMessage().contains("unknown profile \"geo\""));
    }

    @Test
    void coreIsOptionalLikeEveryOtherProfile() {
        FilterSchemaGenerator.Result result = pet(with().profiles("strings"));
        assertEquals(json("[\"strings\"]"), result.capabilities().get("profiles"));
        assertEquals(json("[]"), result.capabilities().get("logicalOperators"));
        assertFalse(result.schema().get("properties").has("$and"), "no logical operator is offered");
        assertFalse(result.warnings().stream().anyMatch(m -> m.contains("conforming")), "declining core costs a claim, not conformance");
    }

    @Test
    void aDroppedLogicalOperatorIsStatedInLogicalOperators() {
        FilterSchemaGenerator.Result result = pet(with().dropOperators("$or", "$nor"));
        assertEquals(json("[\"$and\", \"$not\"]"), result.capabilities().get("logicalOperators"));
        assertFalse(result.schema().get("properties").has("$or"));
        assertTrue(result.schema().get("properties").has("$and"));
        assertFalse(pet(with()).capabilities().has("logicalOperators"), "absent means all four");
    }

    @Test
    void aFieldWithoutEqHasNoShorthand() {
        JsonNode schema = pet(with().dropOperators("$eq")).schema();
        assertEquals(json("{\"$ref\": \"#/$defs/C_status\"}"), schema.get("properties").get("status"));
        Schema check = Schemas.compile(schema);
        assertFalse(accepts(check, "{\"status\": \"available\"}"), "the shorthand is $eq");
        assertTrue(accepts(check, "{\"status\": {\"$ne\": \"available\"}}"));
    }

    @Test
    void descriptionsTradeTokensForProse() {
        String brief = FilterSchemaGenerator.toJson(pet(with()).schema());
        String all = FilterSchemaGenerator.toJson(pet(with().descriptions("all")).schema());
        String none = FilterSchemaGenerator.toJson(pet(with().descriptions("none")).schema());
        assertTrue(none.length() < brief.length() && brief.length() < all.length());
        // The rules an agent gets wrong survive the default mode.
        assertTrue(brief.contains("it does NOT test membership inside an array-valued field"));
    }

    @Test
    void excludeAndMaxDepthBoundTheSurface() {
        JsonNode schema = pet(with().exclude("shelter*", "id")).schema();
        assertFalse(schema.get("properties").has("id"));
        assertFalse(schema.get("properties").has("shelter.city"));
        assertTrue(schema.get("properties").has("name"));

        FilterSchemaGenerator.Result shallow = pet(with().maxDepth(0));
        assertFalse(shallow.schema().get("properties").has("shelter.city"));
        assertTrue(shallow.warnings().stream().anyMatch(w -> w.contains("max-depth")));
    }

    @Test
    void aRecursiveResourceSchemaTerminates() {
        JsonNode schema = generate(RECURSIVE_RESOURCE, with().maxDepth(2)).schema();
        assertEquals(List.of(), Schemas.metaErrors(schema));
        assertTrue(schema.get("properties").has("parent.id"), String.join(", ", fieldPaths(schema)));
    }

    @Test
    void allOfCompositionStillYieldsFields() {
        JsonNode composed = json("""
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "title": "Composed",
                  "$defs": { "Timestamps": { "type": "object", "properties": { "createdAt": { "type": "string", "format": "date-time" } } } },
                  "allOf": [{ "$ref": "#/$defs/Timestamps" }],
                  "type": "object",
                  "properties": { "name": { "type": "string" } }
                }""");
        assertEquals(List.of("createdAt", "name"), sorted(fieldPaths(generate(composed, with()).schema())));
    }

    @Test
    void anUntypedPropertyIsSkippedWithAWarningRatherThanGuessedAt() {
        JsonNode loose = json("""
                {"title": "Loose", "type": "object", "properties": {"known": {"type": "string"}, "anything": {"description": "no type here"}}}""");
        FilterSchemaGenerator.Result result = generate(loose, with());
        assertFalse(result.schema().get("properties").has("anything"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("anything")));
    }

    @Test
    void theCapabilityDocumentDescribesExactlyTheGeneratedFieldSet() {
        JsonNode capabilities = GENERATED.capabilities();
        List<String> atTheRecord = capabilities.get("fields").properties().stream()
                .filter(e -> !e.getValue().has("within")).map(Map.Entry::getKey).toList();
        assertEquals(sorted(fieldPaths(GENERATED.schema())), sorted(atTheRecord));
        // The element members of vaccinations follow it, each within it (SPEC §3.5).
        assertEquals(List.of("vaccinations.vaccine", "vaccinations.administeredAt", "vaccinations.boosterDue"),
                capabilities.get("fields").properties().stream()
                        .filter(e -> e.getValue().has("within")).map(Map.Entry::getKey).toList());
        assertEquals(GRAMMAR.get("$id"), capabilities.get("queryLanguage"));
        assertEquals(json("[\"available\", \"pending\", \"sold\"]"), capabilities.get("fields").get("status").get("values"));
        assertTrue(capabilities.get("fields").get("microchip").get("nullable").booleanValue());
        // §2.2 requires every advertised operator to be one the profiles imply.
        Set<String> enabled = new HashSet<>();
        capabilities.get("profiles").forEach(p -> GRAMMAR.get("x-profiles").get(p.stringValue()).forEach(op -> enabled.add(op.stringValue())));
        for (Map.Entry<String, JsonNode> field : capabilities.get("fields").properties()) {
            field.getValue().get("operators").forEach(op ->
                    assertTrue(enabled.contains(op.stringValue()), field.getKey() + " advertises " + op + ", which no advertised profile provides"));
        }
    }

    @Test
    void theGeneratedSchemasOperatorsAndTheCapabilityDocumentAgree() {
        for (Map.Entry<String, JsonNode> field : GENERATED.capabilities().get("fields").properties()) {
            List<String> advertised = new ArrayList<>();
            field.getValue().get("operators").forEach(op -> advertised.add(op.stringValue()));
            assertEquals(advertised, operators(constraintFor(GENERATED.schema(), GENERATED.capabilities(), field.getKey())),
                    "mismatch on " + field.getKey());
        }
    }

    @Test
    void includeKeepsExactlyTheNamedPathsNestedOnesIncluded() {
        FilterSchemaGenerator.Result result = pet(with().include("status", "shelter.city", "notAField"));
        assertEquals(List.of("shelter.city", "status"), sorted(fieldPaths(result.schema())));
        assertEquals(List.of("shelter.city", "status"), sorted(result.capabilities().get("fields").propertyNames()));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("notAField")));
        Schema check = Schemas.compile(result.schema());
        assertTrue(accepts(check, "{\"status\": \"sold\"}"));
        assertFalse(accepts(check, "{\"name\": \"Fido\"}"));
    }

    @Test
    void unknownAsIsEmittedOnlyWhereUnknownIsReachable() {
        JsonNode schema = FilterSchemaGenerator.generateFilterSchema(PET).schema();
        assertFalse(constraintOf(schema, "name").get("properties").has("$unknownAs"),
                "name is required and non-nullable — $unknownAs would be a constant");
        assertTrue(constraintOf(schema, "microchip").get("properties").has("$unknownAs"),
                "microchip is nullable, so UNKNOWN is reachable and the modifier applies");
    }

    @Test
    void operatorsSelectsWithinTheProfilesRatherThanBeyondThem() {
        FilterSchemaGenerator.Result result = pet(with().profiles("core", "strings").operators("$eq", "$in", "$like", "$between"));
        assertEquals(List.of("$eq", "$in", "$like"), operators(constraintOf(result.schema(), "name")));
        assertTrue(result.warnings().stream().anyMatch(m -> m.contains("$between") && m.contains("ranges")), String.join("\n", result.warnings()));
        assertFalse(mentions(result.schema(), "$between"));
    }

    @Test
    void anUnknownOperatorIsRefusedRatherThanSilentlyDropped() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().operators("$eq", "$matches"))).getMessage().contains("unknown operator \"$matches\""));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().dropOperators("$liek"))).getMessage().contains("unknown operator \"$liek\""));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().operators(List.of()))).getMessage().contains("no operators enabled"));
    }

    @Test
    void dropOperatorsReachesTheSchemaAndTheCapabilityDocumentAlike() {
        FilterSchemaGenerator.Result result = pet(with().profiles("core", "strings").dropOperators("$contains"));
        List<String> ops = operators(constraintOf(result.schema(), "name"));
        assertTrue(ops.contains("$like") && !ops.contains("$contains"));
        assertFalse(mentions(result.schema(), "$contains"));
        for (Map.Entry<String, JsonNode> field : result.capabilities().get("fields").properties()) {
            field.getValue().get("operators").forEach(op -> assertFalse(op.stringValue().equals("$contains"), field.getKey() + " still advertises $contains"));
        }
    }

    @Test
    void anOperatorWhoseDependencyWasDroppedGoesWithIt() {
        FilterSchemaGenerator.Result result = pet(with().profiles("core", "regex").dropOperators("$regex"));
        assertFalse(mentions(result.schema(), "$flags"), "$flags outlived the $regex it depends on");
        assertTrue(result.warnings().stream().anyMatch(m -> m.contains("$flags") && m.contains("$regex")), String.join("\n", result.warnings()));
    }

    @Test
    void theCapabilityDocumentClaimsOnlyTheProfilesOfferedInFull() {
        FilterSchemaGenerator.Result partial = pet(with().profiles("core", "strings", "ranges").dropOperators("$contains"));
        assertEquals(json("[\"core\", \"ranges\"]"), partial.capabilities().get("profiles"));
        assertTrue(FilterSchemaGenerator.toJson(partial.capabilities().get("fields").get("name").get("operators")).contains("\"$like\""));
        assertTrue(partial.warnings().stream().anyMatch(m -> m.contains("\"strings\"") && m.contains("§2.1")));

        FilterSchemaGenerator.Result noCore = pet(with().dropOperators("$exists"));
        assertFalse(FilterSchemaGenerator.toJson(noCore.capabilities().get("profiles")).contains("\"core\""));
        assertTrue(noCore.warnings().stream().anyMatch(m -> m.contains("profile \"core\" is not offered in full ($exists excluded)")));
    }

    @Test
    void noShorthandGivesScalarsTheObjectOnlyForm() {
        JsonNode schema = pet(with().shorthand(false)).schema();
        assertEquals(json("{\"$ref\": \"#/$defs/C_status\"}"), schema.get("properties").get("status"));
        // Leaving the shorthand among the root description's rules would advertise a form this schema rejects.
        assertFalse(schema.get("description").stringValue().contains("bare scalar"));
        assertTrue(pet(with()).schema().get("description").stringValue().contains("bare scalar"));

        Schema check = Schemas.compile(schema);
        assertFalse(accepts(check, "{\"status\": \"available\"}"), "the shorthand should be gone");
        assertTrue(accepts(check, "{\"status\": {\"$eq\": \"available\"}}"));
    }

    @Test
    void maxFilterDepthBoundsHowDeepTheLogicalOperatorsNest() {
        JsonNode flat = pet(with().maxFilterDepth(1)).schema();
        assertTrue(flat.get("properties").propertyNames().stream().noneMatch(k -> k.startsWith("$")));

        JsonNode schema = pet(with().maxFilterDepth(2)).schema();
        JsonNode deeper = schema.get("$defs").get(schema.get("properties").get("$and").get("items").get("$ref").stringValue().replace("#/$defs/", ""));
        assertTrue(deeper.get("properties").propertyNames().stream().noneMatch(k -> k.startsWith("$")));
        assertTrue(deeper.get("properties").has("status"), "every level offers the same fields");
        assertEquals(schema.get("properties").get("status"), deeper.get("properties").get("status"), "levels share the operand defs");

        Schema check = Schemas.compile(schema);
        assertTrue(accepts(check, "{\"$and\": [{\"status\": \"available\"}, {\"name\": {\"$like\": \"F%\"}}]}"));
        assertFalse(accepts(check, "{\"$and\": [{\"$and\": [{\"status\": \"available\"}]}]}"), "two AND levels");
        assertFalse(accepts(check, "{\"$and\": [{\"$or\": [{\"status\": \"available\"}]}]}"), "OR inside AND");
        assertTrue(accepts(check, "{\"status\": {\"$not\": {\"$eq\": \"available\"}}}"));
        assertFalse(accepts(check, "{\"status\": {\"$not\": {\"$not\": {\"$eq\": \"available\"}}}}"), "negated negation");

        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().maxFilterDepth(0))).getMessage().contains("--max-filter-depth"));
    }

    @Test
    void includeReachesEveryLevelOfACappedFilter() {
        JsonNode schema = pet(with().include("status").maxFilterDepth(2)).schema();
        JsonNode deeper = schema.get("$defs").get(schema.get("properties").get("$and").get("items").get("$ref").stringValue().replace("#/$defs/", ""));
        assertEquals(List.of("status"), List.copyOf(deeper.get("properties").propertyNames()));

        Schema check = Schemas.compile(schema);
        assertTrue(accepts(check, "{\"$and\": [{\"status\": \"available\"}]}"));
        assertFalse(accepts(check, "{\"$and\": [{\"name\": \"Fido\"}]}"), "name is not in include");
    }

    @Test
    void theDefaultIsStillOneSelfReferentialFilterNotAChain() {
        assertEquals("#", GENERATED.schema().get("properties").get("$and").get("items").get("$ref").stringValue());
        assertTrue(GENERATED.schema().get("$defs").propertyNames().stream().noneMatch(n -> n.contains("_depth_")));
    }

    @Test
    void limitsPublishTheProvidersRealBounds() {
        assertEquals(json("{\"maxDepth\": 10, \"maxClauses\": 40, \"maxSetLength\": 1000}"),
                pet(with().limit("maxClauses", 40)).capabilities().get("limits"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().limit("maxNesting", 4))).getMessage().contains("unknown limit \"maxNesting\""));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> pet(with().limit("maxDepth", 0))).getMessage().contains("must be a positive integer"));

        // A schema that refuses nesting past n and a document claiming deeper would contradict each other.
        assertEquals(3, pet(with().maxFilterDepth(3)).capabilities().get("limits").get("maxDepth").intValue());
        FilterSchemaGenerator.Result both = pet(with().maxFilterDepth(3).limits(Map.of("maxDepth", 9)));
        assertEquals(9, both.capabilities().get("limits").get("maxDepth").intValue());
        assertTrue(both.warnings().stream().anyMatch(m -> m.contains("maxDepth")));
    }

    @Test
    void aConfigFileIsTheSelection(@TempDir Path dir) throws Exception {
        Files.copy(Spec.path("examples", "pet.schema.json"), dir.resolve("pet.schema.json"));
        JsonNode config = json("""
                {"resource": "pet.schema.json", "profiles": ["core", "strings"], "dropOperators": ["$contains"],
                 "shorthand": false, "limits": {"maxDepth": 4}, "out": "pet.filter.json"}""");
        FilterSchemaOptions options = FilterSchemaOptions.fromJson(config, dir);
        assertEquals(dir.toAbsolutePath().resolve("pet.schema.json").toString(), options.source().orElseThrow());
        assertEquals(List.of("$contains"), options.dropOperators().orElseThrow());
        assertFalse(options.shorthand());
        assertEquals(json("4"), options.limits().orElseThrow().get("maxDepth"));

        // The schema the config describes is generated without further arguments.
        JsonNode schema = FilterSchemaGenerator.generateFilterSchema(Spec.json("examples", "pet.schema.json"), options).schema();
        assertFalse(mentions(schema, "$contains"));
        assertEquals(json("{\"$ref\": \"#/$defs/C_status\"}"), schema.get("properties").get("status"));

        // A list may be a comma-separated string, as on the command line.
        FilterSchemaOptions listed = FilterSchemaOptions.fromJson(json("{\"profiles\": \"core, strings ,\", \"include\": \"\"}"));
        assertEquals(List.of("core", "strings"), listed.profiles().orElseThrow());
        assertTrue(listed.include().isEmpty());
    }

    @Test
    void aMisspelledConfigKeyIsRefusedRatherThanIgnored() {
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> FilterSchemaOptions.fromJson(json("{\"profiles\": [\"core\"], \"dropOperator\": [\"$exists\"]}")))
                .getMessage().contains("unknown key \"dropOperator\""));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FilterSchemaOptions.fromJson(json("[\"core\"]")))
                .getMessage().contains("must contain a JSON object"));
    }

    @Test
    void maxDepthRefusesAValueThatIsNotANumber() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FilterSchemaOptions.fromJson(json("{\"maxDepth\": \"deep\"}")))
                .getMessage().contains("--max-depth must be an integer"));
        assertEquals(0, FilterSchemaOptions.fromJson(json("{\"maxDepth\": \"0\"}")).maxDepth().orElseThrow());
    }

    @Test
    void theResultIsIndependentOfItsInputs() {
        // Values copied out of the resource and the grammar are copies: editing the output leaves both alone.
        JsonNode resource = PET.deepCopy();
        FilterSchemaGenerator.Result result = generate(resource, with());
        ((ObjectNode) result.schema().get("$defs").get("V_species")).withArray("enum").add("hamster");
        ((ObjectNode) result.capabilities().get("fields").get("species")).withArray("values").add("hamster");
        assertEquals(PET, resource);
        assertEquals(Spec.json("open-predicate-schema.json"), Grammar.schema());
        assertNotNull(FilterSchemaGenerator.generateCapabilities(resource, FilterSchemaOptions.defaults()).get("fields"));
        assertEquals(4, generate(resource, with()).schema().get("$defs").get("V_species").get("enum").size());
    }
}
