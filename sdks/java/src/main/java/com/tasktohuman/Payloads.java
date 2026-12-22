package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Turns the free-form JSON of a task (payload, edited values, response fields) into your own classes. */
public final class Payloads {
    private Payloads() {}

    /**
     * Converts with a plain Jackson mapper that ignores unknown properties.
     *
     * @param <T> your class
     * @param json the JSON, such as {@code task.payload()}; may be null
     * @param type your class
     * @return the value, or null when {@code json} is null
     * @throws IllegalArgumentException when the JSON does not fit the class
     */
    public static <T> T convert(JsonNode json, Class<T> type) {
        return convert(json, type, Json.PLAIN);
    }

    /**
     * Converts with your own mapper (naming, date formats, modules).
     *
     * @param <T> your class
     * @param json the JSON, such as {@code task.payload()}; may be null
     * @param type your class
     * @param mapper your mapper
     * @return the value, or null when {@code json} is null
     * @throws IllegalArgumentException when the JSON does not fit the class
     */
    public static <T> T convert(JsonNode json, Class<T> type, ObjectMapper mapper) {
        return json == null ? null : mapper.convertValue(json, type);
    }
}
