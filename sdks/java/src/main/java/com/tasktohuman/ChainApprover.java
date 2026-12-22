package com.tasktohuman;

/**
 * One person of a consensus step in a task's own chain: by id (preferred) or by email address.
 *
 * @param human the human's id, or null
 * @param email the email address of exactly one active human of the workspace, or null
 * @param canDecideAlone true when this person's answer decides the step whatever the others say; null for the default
 */
public record ChainApprover(String human, String email, Boolean canDecideAlone) {
    /** Checks that exactly one of id and email is given. */
    public ChainApprover {
        Json.requireOne("ChainApprover", human, email);
    }

    /**
     * Names a human by id.
     *
     * @param humanId the id
     * @return the approver
     */
    public static ChainApprover human(String humanId) {
        return new ChainApprover(humanId, null, null);
    }

    /**
     * Names a human by email address.
     *
     * @param email the address
     * @return the approver
     */
    public static ChainApprover email(String email) {
        return new ChainApprover(null, email, null);
    }

    /**
     * This person's answer decides the step whatever the others say.
     *
     * @return a copy with that right
     */
    public ChainApprover decidingAlone() {
        return new ChainApprover(human, email, true);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "ChainApprover[human=" + human + "]";
    }
}
