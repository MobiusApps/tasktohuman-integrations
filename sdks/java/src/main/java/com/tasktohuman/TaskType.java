package com.tasktohuman;

import java.util.List;

/**
 * A task type: what a task of this type takes and whom it asks.
 *
 * @param key the key to send when creating a task
 * @param name the name
 * @param kind {@code approval} or {@code follow_up}
 * @param steps the chain's steps, in order
 * @param chainOverride true when a task may bring its own chain, see {@link CreateTaskRequest.Builder#chain}
 * @param fields the fields a task of this type takes in its payload, in order
 * @param defaultDeadlineMinutes minutes until a task expires when you send no deadline; null when it has none
 */
public record TaskType(
        String key,
        String name,
        String kind,
        List<Step> steps,
        boolean chainOverride,
        List<Field> fields,
        Integer defaultDeadlineMinutes) {
    /** Copies the lists. */
    public TaskType {
        steps = Json.listOf(steps);
        fields = Json.listOf(fields);
    }

    /**
     * One step of a task type's chain.
     *
     * @param step the step's number in the chain, from 1: what an {@link Approver} refers to
     * @param assignment {@code human} (the task type names the human), {@code at_creation} (you name any human) or
     *     {@code group} (you name a member of the group)
     * @param group only on a group step: the group to choose from; null otherwise
     * @param approvalsNeeded only on an open consensus step: how many approvals decide it; null otherwise
     * @param maxApprovers only on an open consensus step: the most people you may name for it; null otherwise
     */
    public record Step(int step, String assignment, GroupRef group, Integer approvalsNeeded, Integer maxApprovers) {
        /**
         * Whether you must name this step's human when creating a task.
         *
         * @return true when the assignment is not {@code human}
         */
        public boolean open() {
            return !"human".equals(assignment);
        }
    }

    /**
     * One field of a task type's payload.
     *
     * @param key the field's key
     * @param label the label the person sees
     * @param type {@code text}, {@code long_text}, {@code number}, {@code boolean}, {@code email} or {@code url}
     * @param required true when a task must send it
     * @param sensitive true when it is never shown in notifications, only on the task page
     * @param editable true when the person may change the value before approving
     */
    public record Field(
            String key, String label, String type, boolean required, boolean sensitive, boolean editable) {}
}
