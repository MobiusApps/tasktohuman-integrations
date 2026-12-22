package com.tasktohuman;

import java.time.Instant;

/**
 * One person's answer on a consensus step.
 *
 * @param by the person
 * @param override true when this person can decide alone
 * @param answer {@code approved}, {@code rejected}, or null while they have not answered
 * @param at when they answered, or null
 * @param comment what they wrote; null when nothing, and in lists without details
 */
public record QuorumAnswer(HumanRef by, boolean override, String answer, Instant at, String comment) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "QuorumAnswer[by=" + by + ", answer=" + answer + "]";
    }
}
