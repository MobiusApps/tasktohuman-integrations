package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The plan and every feature and limit as it applies now.
 *
 * @param plan the plan's key; may be null
 * @param entitlements a feature is true or false, a limit a whole number; a JSON null means unlimited
 */
public record Entitlements(String plan, Map<String, JsonNode> entitlements) {
    /** Copies the map, keeping its order. */
    public Entitlements {
        entitlements =
                entitlements == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(entitlements));
    }
}
