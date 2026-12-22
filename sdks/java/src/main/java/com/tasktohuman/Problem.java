package com.tasktohuman;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * The API's error document (RFC 9457). Branch on {@code code}. Everything but title, status and code may be null.
 *
 * @param type a URL about the kind of error
 * @param title a sentence for people
 * @param status the HTTP status
 * @param code a stable code, see https://docs.tasktohuman.com/errors
 * @param errors validation problems by field ({@code payload.<key>} for payload fields); empty when none
 * @param feature the plan feature that is missing
 * @param availableFrom the first plan that has the feature
 * @param reason why it was refused
 * @param limit the limit that was reached
 * @param max the limit's value
 * @param state the task's state
 * @param action the task's decision
 * @param needed credits the task would hold
 * @param available the organization's free credits
 * @param held credits open tasks hold
 * @param autoBuy whether automatic buying of credits is on
 * @param traceId names this request when you contact support
 */
public record Problem(
        String type,
        String title,
        int status,
        String code,
        Map<String, List<FieldMessage>> errors,
        String feature,
        String availableFrom,
        String reason,
        String limit,
        Long max,
        String state,
        String action,
        Integer needed,
        Integer available,
        Integer held,
        Boolean autoBuy,
        @JsonProperty("traceId") String traceId) {
    /** Copies the map. */
    public Problem {
        errors = errors == null ? Map.of() : Map.copyOf(errors);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "Problem[status=" + status + ", code=" + code + "]";
    }
}
