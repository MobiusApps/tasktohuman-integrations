package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/**
 * A task, as create, get, list and cancel return it.
 *
 * @param id the task's id
 * @param state one of the constants of this class; other values may be added later
 * @param taskType the task type's key
 * @param title the title
 * @param test true for a task created in test mode
 * @param owner the human who holds the task now; null once it is finished
 * @param expiresAt when it expires; may be null
 * @param createdAt when it was created
 * @param finishedAt when it was resolved, expired or cancelled; null while it is open
 * @param escalations how many times the task moved to a later step of the chain
 * @param decision the outcome; null while the task is open
 * @param payload the fields the task was created with; null in lists without details and on create
 * @param quorum only on tasks with a consensus step; null otherwise
 * @param payloadSha256 SHA-256 (hex) of the stored payload, as the audit trail records it; null where payload is
 * @param urgency {@link #NORMAL} or {@link #HIGH}
 * @param tags tags a routing rule added; empty when none
 * @param files the files the task was created with; empty when none, and in lists without details
 */
public record Task(
        String id,
        String state,
        String taskType,
        String title,
        boolean test,
        HumanRef owner,
        Instant expiresAt,
        Instant createdAt,
        Instant finishedAt,
        int escalations,
        Decision decision,
        JsonNode payload,
        Quorum quorum,
        String payloadSha256,
        String urgency,
        List<String> tags,
        List<TaskFile> files) {
    /** State {@code open}. */
    public static final String OPEN = "open";
    /** State {@code notified}. */
    public static final String NOTIFIED = "notified";
    /** State {@code acknowledged}. */
    public static final String ACKNOWLEDGED = "acknowledged";
    /** State {@code resolved}; final. */
    public static final String RESOLVED = "resolved";
    /** State {@code expired}; final. */
    public static final String EXPIRED = "expired";
    /** State {@code cancelled}; final. */
    public static final String CANCELLED = "cancelled";
    /** Urgency {@code normal}. */
    public static final String NORMAL = "normal";
    /** Urgency {@code high}: marked in the app and in email subjects; it never changes a timer. */
    public static final String HIGH = "high";

    /** Turns JSON nulls into null, copies the lists and fills in the default urgency. */
    public Task {
        payload = Json.orNull(payload);
        urgency = urgency == null ? NORMAL : urgency;
        tags = Json.listOf(tags);
        files = Json.listOf(files);
    }

    /**
     * Whether the task has reached a final state.
     *
     * @return true when it is resolved, expired or cancelled
     */
    public boolean finished() {
        return RESOLVED.equals(state) || EXPIRED.equals(state) || CANCELLED.equals(state);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "Task[id=" + id + ", state=" + state + "]";
    }
}
