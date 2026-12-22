package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The repository's shared fixtures, read where they are. */
final class Fixtures {
    static final ObjectMapper MAPPER = new ObjectMapper();
    static final String TASK_ID = "01a1e3a7-6489-7106-aa3a-c976287f9999";

    private Fixtures() {}

    static JsonNode repo(String path) {
        return json(text(Path.of("..", "..").resolve(path)));
    }

    static String text(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One of fixtures/api/*.json. */
    record Fixture(JsonNode request, JsonNode response) {
        String path() {
            return request.get("path").textValue();
        }

        ObjectNode body() {
            return response.get("body").deepCopy();
        }

        FakeTransport.Reply reply() {
            return FakeTransport.json(response.get("status").intValue(), body());
        }
    }

    static Fixture api(String name) {
        JsonNode file = repo("fixtures/api/" + name + ".json");
        return new Fixture(file.get("request"), file.get("response"));
    }

    static ObjectNode object(String text) {
        return (ObjectNode) json(text.replace('\'', '"'));
    }
}
