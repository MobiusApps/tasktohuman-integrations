package com.tasktohuman;

import java.time.Duration;
import java.util.List;

/**
 * One step of a task's own chain: one human, or a consensus step. Use the factory methods.
 *
 * @param human the human's id, or null
 * @param email the human's email address, or null
 * @param approvers the people of a consensus step (2 to 10), or null
 * @param approvalsNeeded how many approvals decide a consensus step, or null
 * @param waitSeconds how long the step waits for an answer before the task moves on
 * @param remind whether to remind at half the wait; null for the default (true)
 */
public record ChainStep(
        String human,
        String email,
        List<ChainApprover> approvers,
        Integer approvalsNeeded,
        long waitSeconds,
        Boolean remind) {
    /** Copies the list. */
    public ChainStep {
        approvers = approvers == null ? null : List.copyOf(approvers);
    }

    /**
     * A step that asks one human, by id.
     *
     * @param humanId the id
     * @param wait how long to wait for an answer, in whole seconds
     * @return the step
     */
    public static ChainStep human(String humanId, Duration wait) {
        return new ChainStep(humanId, null, null, null, wait.toSeconds(), null);
    }

    /**
     * A step that asks one human, by email address.
     *
     * @param email the address
     * @param wait how long to wait for an answer, in whole seconds
     * @return the step
     */
    public static ChainStep email(String email, Duration wait) {
        return new ChainStep(null, email, null, null, wait.toSeconds(), null);
    }

    /**
     * A consensus step.
     *
     * @param approvers 2 to 10 different people
     * @param approvalsNeeded how many approvals decide the step, from 2 to the number of people
     * @param wait how long to wait for the answers, in whole seconds
     * @return the step
     */
    public static ChainStep consensus(List<ChainApprover> approvers, int approvalsNeeded, Duration wait) {
        return new ChainStep(null, null, approvers, approvalsNeeded, wait.toSeconds(), null);
    }

    /**
     * The same step without the reminder at half the wait.
     *
     * @return a copy
     */
    public ChainStep withoutReminder() {
        return new ChainStep(human, email, approvers, approvalsNeeded, waitSeconds, false);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "ChainStep[human=" + human + ", waitSeconds=" + waitSeconds + "]";
    }
}
