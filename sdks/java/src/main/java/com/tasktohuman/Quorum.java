package com.tasktohuman;

import java.util.List;

/**
 * The state of a consensus step (several people, N approvals).
 *
 * @param needed how many approvals decide the step
 * @param approvals approvals so far
 * @param rejections rejections so far
 * @param outcome {@code met}, {@code override}, {@code rejected}, {@code not_met}, or null while it is open
 * @param answers every person's answer
 */
public record Quorum(int needed, int approvals, int rejections, String outcome, List<QuorumAnswer> answers) {
    /** Copies the list. */
    public Quorum {
        answers = Json.listOf(answers);
    }
}
