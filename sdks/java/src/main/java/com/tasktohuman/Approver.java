package com.tasktohuman;

/**
 * The human of one open step: by id (preferred) or by email address.
 *
 * @param step the step's number in the task type's chain, from 1
 * @param human the human's id, or null
 * @param email the email address of exactly one active human of the workspace, or null
 */
public record Approver(int step, String human, String email) {
    /** Checks that exactly one of id and email is given. */
    public Approver {
        Json.requireOne("Approver", human, email);
    }

    /**
     * Names a human by id.
     *
     * @param step the step's number, from 1
     * @param humanId the id, see {@link TaskToHuman#listHumans}
     * @return the approver
     */
    public static Approver human(int step, String humanId) {
        return new Approver(step, humanId, null);
    }

    /**
     * Names a human by email address.
     *
     * @param step the step's number, from 1
     * @param email the address
     * @return the approver
     */
    public static Approver email(int step, String email) {
        return new Approver(step, null, email);
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "Approver[step=" + step + ", human=" + human + "]";
    }
}
