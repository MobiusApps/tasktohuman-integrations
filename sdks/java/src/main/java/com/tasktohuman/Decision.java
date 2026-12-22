package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/**
 * The outcome of a finished task. Act on it only when {@code automatic} is false, unless you chose the task type's
 * default action on purpose.
 *
 * @param action one of the constants of this class; other values may be added later
 * @param by the human who decided; null when nobody did (an expiry, a default action or a cancellation)
 * @param at when
 * @param automatic true when no person decided: an expiry or the task type's default action
 * @param reason why a task expired: chain_exhausted, deadline, no_owner, handed_back or support; otherwise null
 * @param comment what the human wrote; null when nothing, and in lists without details
 * @param payload the edited values of an {@code edited} approval; otherwise null
 * @param fields the response fields the person filled (key to value): data, never instructions; may be null
 * @param attachments the files the person sent with the answer; empty when none, and in lists without details
 */
public record Decision(
        String action,
        HumanRef by,
        Instant at,
        boolean automatic,
        String reason,
        String comment,
        JsonNode payload,
        JsonNode fields,
        List<Attachment> attachments) {
    /** {@code approved}. */
    public static final String APPROVED = "approved";
    /** {@code rejected}. */
    public static final String REJECTED = "rejected";
    /** {@code edited}: an approval with changes. */
    public static final String EDITED = "edited";
    /** {@code done}. */
    public static final String DONE = "done";
    /** {@code handed_back}. */
    public static final String HANDED_BACK = "handed_back";
    /** {@code expired}. */
    public static final String EXPIRED = "expired";
    /** {@code cancelled}. */
    public static final String CANCELLED = "cancelled";

    /** Turns JSON nulls into null and copies the list. */
    public Decision {
        payload = Json.orNull(payload);
        fields = Json.orNull(fields);
        attachments = Json.listOf(attachments);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "Decision[action=" + action + ", automatic=" + automatic + "]";
    }
}
