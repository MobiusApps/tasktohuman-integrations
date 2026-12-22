package com.tasktohuman;

import java.time.Instant;
import java.util.List;

/**
 * The body TaskToHuman posts to your callback URL when a task finishes. It has no owner, deadline or payload: read
 * those with {@link TaskToHuman#getTask}.
 *
 * @param id the task's id
 * @param state the final state, see the constants of {@link Task}
 * @param taskType the task type's key
 * @param title the title
 * @param test true for a task created in test mode
 * @param decision the outcome
 * @param quorum only after a consensus step; null otherwise
 * @param urgency {@link Task#NORMAL} or {@link Task#HIGH}
 * @param tags tags a routing rule added; empty when none
 * @param routing how the task was routed; null in callbacks from before routing rules existed
 * @param files the files the task was created with; empty when none
 * @param escalations how many times the task moved to a later step of the chain
 * @param createdAt when the task was created
 */
public record CallbackTask(
        String id,
        String state,
        String taskType,
        String title,
        boolean test,
        Decision decision,
        Quorum quorum,
        String urgency,
        List<String> tags,
        Routing routing,
        List<TaskFile> files,
        int escalations,
        Instant createdAt) {
    /** Copies the lists and fills in the default urgency. */
    public CallbackTask {
        urgency = urgency == null ? Task.NORMAL : urgency;
        tags = Json.listOf(tags);
        files = Json.listOf(files);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "CallbackTask[id=" + id + ", state=" + state + "]";
    }

    /**
     * How a task was routed.
     *
     * @param rule the routing rule that matched when the task was created; null when none did
     */
    public record Routing(Rule rule) {}

    /**
     * A routing rule, as it was named when the task was created.
     *
     * @param id the rule's id
     * @param name the rule's name; may be null
     */
    public record Rule(String id, String name) {}
}
