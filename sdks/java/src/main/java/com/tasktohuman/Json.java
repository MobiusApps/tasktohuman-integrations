package com.tasktohuman;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.StdScalarSerializer;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.List;

/** The SDK's own JSON handling. Its mappers are private to the SDK, so no caller's configuration can change them. */
final class Json {
    /** The API's shapes: snake_case, ISO 8601 times, unknown properties ignored, nulls not sent. */
    static final ObjectMapper API = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .defaultPropertyInclusion(JsonInclude.Value.construct(
                    JsonInclude.Include.NON_NULL, JsonInclude.Include.ALWAYS))
            .addModule(new SimpleModule()
                    .addSerializer(Instant.class, new InstantWriter())
                    .addDeserializer(Instant.class, new InstantReader()))
            .build();

    /** For the caller's own classes when they give no mapper: Jackson's defaults, unknown properties ignored. */
    static final ObjectMapper PLAIN = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** For stored tokens: the names of the Java properties. */
    static final ObjectMapper STORED =
            API.copy().setPropertyNamingStrategy(PropertyNamingStrategies.LOWER_CAMEL_CASE);

    private Json() {}

    /** Reads an API answer. The error never quotes the body: it can hold personal data or tokens. */
    static <T> T read(TransportResponse response, JavaType type) {
        T value = null;
        try {
            value = API.readValue(response.body(), type);
        } catch (IOException e) {
            // Reported below, without the cause: Jackson's messages quote the text they could not read.
        }
        if (value == null) {
            throw new TaskToHumanException(
                    "The API answered " + response.status() + " with a body that is not the expected JSON.");
        }
        return value;
    }

    static <T> T read(TransportResponse response, Class<T> type) {
        return read(response, API.constructType(type));
    }

    /** The body as a tree, or null when it is not JSON. */
    static JsonNode readTree(byte[] body) {
        try {
            return orNull(API.readTree(body));
        } catch (IOException e) {
            return null;
        }
    }

    static byte[] write(Object value) {
        try {
            return API.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The request cannot be written as JSON.", e);
        }
    }

    static JsonNode toTree(Object value, ObjectMapper mapper) {
        return value == null ? null : orNull(mapper.valueToTree(value));
    }

    static JsonNode orNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node;
    }

    static <T> List<T> listOf(List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }

    static void requireOne(String what, String human, String email) {
        if ((human == null) == (email == null)) {
            throw new IllegalArgumentException(what + ": give either the human's id or an email address.");
        }
    }

    private static final class InstantWriter extends StdScalarSerializer<Instant> {
        private static final long serialVersionUID = 1L;

        InstantWriter() {
            super(Instant.class);
        }

        @Override
        public void serialize(Instant value, JsonGenerator out, SerializerProvider provider) throws IOException {
            out.writeString(value.toString());
        }
    }

    private static final class InstantReader extends StdScalarDeserializer<Instant> {
        private static final long serialVersionUID = 1L;

        InstantReader() {
            super(Instant.class);
        }

        @Override
        public Instant deserialize(JsonParser in, DeserializationContext context) throws IOException {
            String text = in.getValueAsString();
            try {
                return Instant.parse(text == null ? "" : text);
            } catch (DateTimeException e) {
                return (Instant) context.handleWeirdStringValue(Instant.class, text, "not an ISO 8601 time");
            }
        }
    }
}
