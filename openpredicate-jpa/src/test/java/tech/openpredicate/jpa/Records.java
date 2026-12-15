package tech.openpredicate.jpa;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Loading JSON records into the test entities, and the allowlist that exposes all of them. */
final class Records {

    private Records() {}

    /** Every key path in {@code node}, as a binding's fields name it (§3.2 form). */
    static Set<String> keyPaths(JsonNode node, String prefix) {
        return keyPaths(node, prefix, true);
    }

    /** With {@code intoArrays} false, an array's path but none of its elements' members, which exposing it exposes (§3.5). */
    static Set<String> keyPaths(JsonNode node, String prefix, boolean intoArrays) {
        Set<String> out = new LinkedHashSet<>();
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> member : node.properties()) {
                String escaped = member.getKey().replace("\\", "\\\\").replace(".", "\\.").replace("[", "\\[").replace("]", "\\]");
                if (prefix.isEmpty() && escaped.startsWith("$")) {
                    escaped = "$" + escaped;
                }
                String path = prefix.isEmpty() ? escaped : prefix + "." + escaped;
                out.add(path);
                out.addAll(keyPaths(member.getValue(), path, intoArrays));
            }
        } else if (node.isArray() && intoArrays) {
            for (JsonNode element : node) {
                out.addAll(keyPaths(element, prefix, true));
            }
        }
        return out;
    }

    static Set<String> keyPaths(JsonNode records) {
        return keyPaths(records, true);
    }

    static Set<String> keyPaths(JsonNode records, boolean intoArrays) {
        Set<String> out = new LinkedHashSet<>();
        for (JsonNode record : records) {
            out.addAll(keyPaths(record, "", intoArrays));
        }
        return out;
    }

    static void load(String dataset, JsonNode records, boolean hybrid, boolean typed) {
        Postgres.transaction(em -> {
            for (JsonNode r : records) {
                String id = r.get("id").asString();
                em.persist(new DocRecord(dataset, id, r.toString()));
                if (hybrid) {
                    HybridRecord h = new HybridRecord(dataset, id, r.toString());
                    h.status = text(r, "status");
                    h.name = text(r, "name");
                    h.weightKg = r.has("weightKg") && !r.get("weightKg").isNull() ? r.get("weightKg").asDouble() : null;
                    h.neutered = r.has("neutered") && !r.get("neutered").isNull() ? r.get("neutered").asBoolean() : null;
                    em.persist(h);
                }
                if (typed) {
                    em.persist(typed(r));
                }
            }
        });
    }

    private static TypedRecord typed(JsonNode r) {
        TypedRecord t = new TypedRecord(r.get("id").asString());
        t.name = text(r, "name");
        t.species = text(r, "species");
        t.status = r.has("status") ? TypedRecord.Status.valueOf(r.get("status").asString()) : null;
        t.born = r.has("born") ? LocalDate.parse(r.get("born").asString()) : null;
        t.weightKg = r.has("weightKg") ? r.get("weightKg").asDouble() : null;
        t.neutered = r.has("neutered") ? r.get("neutered").asBoolean() : null;
        t.microchip = text(r, "microchip");
        t.microchipPresent = r.has("microchip");
        t.priceCents = r.has("priceCents") ? r.get("priceCents").asInt() : null;
        t.costCents = r.has("costCents") ? r.get("costCents").asLong() : null;
        t.rate = r.has("$rate") ? r.get("$rate").asInt() : null;
        t.sizeRaw = text(r, "size.raw");
        if (r.has("shelter")) {
            JsonNode s = r.get("shelter");
            t.shelter = new TypedRecord.Shelter();
            t.shelter.name = text(s, "name");
            t.shelter.city = text(s, "city");
            t.shelter.capacity = s.has("capacity") ? s.get("capacity").asInt() : null;
        }
        r.path("tags").forEach(tag -> t.tags.add(tag.asString()));
        for (JsonNode v : r.path("vaccinations")) {
            TypedRecord.Vaccination vaccination = new TypedRecord.Vaccination();
            vaccination.vaccine = text(v, "vaccine");
            vaccination.administeredAt = v.has("administeredAt") ? OffsetDateTime.parse(v.get("administeredAt").asString()) : null;
            vaccination.boosterDue = v.has("boosterDue") ? LocalDate.parse(v.get("boosterDue").asString()) : null;
            t.vaccinations.add(vaccination);
        }
        return t;
    }

    private static String text(JsonNode node, String member) {
        JsonNode value = node.get(member);
        return value == null || value.isNull() ? null : value.asString();
    }
}
