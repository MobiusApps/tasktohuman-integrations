package com.tasktohuman;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** Drift checks: the SDK against openapi/public-v1.json, pom.xml and the README. */
class ContractTest {
    private static final JsonNode SPEC = Fixtures.repo("openapi/public-v1.json");
    private static final JsonNode SCHEMAS = SPEC.at("/components/schemas");

    private static Set<String> keys(JsonNode object) {
        Set<String> keys = new TreeSet<>();
        object.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static Set<String> components(Class<?> type) {
        Set<String> names = new TreeSet<>();
        Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .map(name -> type == Problem.class && name.equals("traceId")
                        ? name
                        : name.replaceAll("([A-Z])", "_$1").toLowerCase(java.util.Locale.ROOT))
                .forEach(names::add);
        return names;
    }

    @Test
    void recordsHaveTheSchemasProperties() {
        Map.ofEntries(
                        Map.entry("PublicTaskView", Task.class),
                        Map.entry("PublicDecisionView", Decision.class),
                        Map.entry("PublicAttachmentView", Attachment.class),
                        Map.entry("PublicTaskFileView", TaskFile.class),
                        Map.entry("PublicStagedFileView", StagedFile.class),
                        Map.entry("PublicHumanRef", HumanRef.class),
                        Map.entry("PublicQuorumView", Quorum.class),
                        Map.entry("PublicQuorumAnswerView", QuorumAnswer.class),
                        Map.entry("PublicTaskList", Page.class),
                        Map.entry("PublicTaskTypeList", Page.class),
                        Map.entry("PublicHumanList", Page.class),
                        Map.entry("PublicTaskTypeView", TaskType.class),
                        Map.entry("PublicTaskTypeField", TaskType.Field.class),
                        Map.entry("PublicStepView", TaskType.Step.class),
                        Map.entry("PublicGroupRef", GroupRef.class),
                        Map.entry("PublicProblem", Problem.class),
                        Map.entry("PublicFieldMessage", FieldMessage.class),
                        Map.entry("ApiKeyMeResponse", Me.class),
                        Map.entry("NamedRef", NamedRef.class),
                        Map.entry("ApiKeyRef", ApiKeyRef.class),
                        Map.entry("PublicEntitlementsResponse", Entitlements.class))
                .forEach((schema, type) ->
                        assertEquals(keys(SCHEMAS.at("/" + schema + "/properties")), components(type), schema));
    }

    @Test
    void createTaskHasTheSchemasProperties() {
        JsonNode properties = SCHEMAS.at("/CreateTaskBody/properties");
        Set<String> fields = new TreeSet<>();
        Arrays.stream(CreateTaskRequest.class.getDeclaredFields())
                .filter(field -> !field.isSynthetic())
                .map(field -> field.getName().replaceAll("([A-Z])", "_$1").toLowerCase(java.util.Locale.ROOT))
                .forEach(fields::add);
        assertEquals(keys(properties), fields);
        assertEquals(keys(properties.at("/approvers/items/properties")), components(Approver.class));
        assertEquals(keys(properties.at("/chain/items/properties")), components(ChainStep.class));
        assertEquals(
                keys(properties.at("/chain/items/properties/approvers/items/properties")), components(ChainApprover.class));
    }

    /** Fills every text and JSON component of every record with a marker, so a new record cannot be forgotten. */
    @Test
    void toStringShowsNothingPersonal() throws Exception {
        java.time.Instant now = java.time.Instant.EPOCH;
        for (Class<?> type : new Class<?>[] {
            Task.class, CallbackTask.class, Decision.class, QuorumAnswer.class, Quorum.class, HumanRef.class, NamedRef.class, Me.class,
            Attachment.class, TaskFile.class, StagedFile.class, AttachmentFile.class, FileUpload.class, Approver.class,
            ChainApprover.class, ChainStep.class, Problem.class, TokenSet.class, Authorization.class
        }) {
            RecordComponent[] parts = type.getRecordComponents();
            Object[] values = new Object[parts.length];
            for (int i = 0; i < parts.length; i++) {
                String name = parts[i].getName();
                Class<?> part = parts[i].getType();
                boolean open = Set.of("id", "state", "action", "answer", "code", "outcome").contains(name);
                values[i] = part == String.class ? (open ? "shown" : "PERSONAL")
                        : part == JsonNode.class ? Fixtures.object("{'a':'PERSONAL'}")
                        : part == HumanRef.class ? new HumanRef("shown", "PERSONAL")
                        : part == NamedRef.class ? new NamedRef("shown", "PERSONAL")
                        : part == ApiKeyRef.class ? new ApiKeyRef("shown", "shown", "live")
                        : part == Decision.class ? new Decision("approved", null, now, false, null, "PERSONAL", null, null, null)
                        : part == byte[].class ? new byte[3]
                        : part == RequestBody.class ? RequestBody.of(new byte[3])
                        : part == java.time.Instant.class ? now
                        : part == int.class ? (Object) 1 : part == long.class ? (Object) 1L : part == boolean.class ? (Object) false : null;
                if (part == String.class && name.equals("human")) {
                    values[i] = null; // Only one of id and address.
                }
            }
            if (type == Quorum.class) {
                values[4] = java.util.List.of(new QuorumAnswer(new HumanRef("shown", "PERSONAL"), false, "approved", now, "PERSONAL"));
            }
            Class<?>[] types = Arrays.stream(parts).map(RecordComponent::getType).toArray(Class<?>[]::new);
            String text = type.getDeclaredConstructor(types).newInstance(values).toString();
            assertTrue(!text.contains("PERSONAL"), text);
        }
        assertEquals("Task[id=a, state=open]",
                new Task("a", "open", "t", "x", false, null, null, null, null, 0, null, null, null, null, null, null, null).toString());
    }

    @Test
    void theClientCoversEveryOperation() {
        Set<String> operations = new TreeSet<>();
        SPEC.get("paths").forEach(path -> path.forEach(operation -> operations.add(operation.path("operationId").asText())));
        // createTaskFromWebhook is for no-code tools (a secret URL, no API key).
        assertEquals(
                new TreeSet<>(Set.of("cancelTask", "createTask", "createTaskFromWebhook", "downloadTaskAttachment", "getEntitlements",
                        "getMe", "getTask", "getTaskType", "listHumans", "listTaskTypes", "listTasks", "uploadTaskFile")),
                operations);
    }

    @Test
    void theVersionIsTheSameEverywhere() {
        String version = "<version>" + Version.VERSION + "</version>";
        assertTrue(Fixtures.text(Path.of("pom.xml")).contains("<artifactId>tasktohuman</artifactId>\n  <!-- Also in Version.java (a test keeps them equal). -->\n  " + version));
        assertTrue(Fixtures.text(Path.of("README.md")).contains(version));
        assertTrue(Fixtures.text(Path.of("CHANGELOG.md")).contains("## " + Version.VERSION));
    }

    /** The examples under src/test/java/com/tasktohuman/examples are compiled and run; the README shows the same text. */
    @Test
    void theReadmeShowsTheTestedExamples() {
        String readme = Fixtures.text(Path.of("README.md"));
        for (String name : new String[] {"CircuitBreakerTransport", "OkHttpTransport", "OwnHttpClient"}) {
            String source = Fixtures.text(Path.of("src/test/java/com/tasktohuman/examples", name + ".java"));
            String example = source.substring(source.indexOf("// README\n") + 10, source.indexOf("// README end")).stripTrailing();
            assertTrue(readme.contains(example), name);
        }
    }
}
