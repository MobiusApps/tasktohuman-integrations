package com.tasktohuman;

import java.time.Duration;

/** waitForDecision ran out of time. The task goes on; {@link #task()} is the last state seen. */
public final class WaitTimeoutException extends TaskToHumanException {
    private static final long serialVersionUID = 1L;

    private final transient Task task;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param task the last state seen
     * @param timeout how long the wait was
     */
    public WaitTimeoutException(Task task, Duration timeout) {
        super("Task " + task.id() + " was not finished after " + timeout.toMillis() + " ms (state: " + task.state()
                + ").");
        this.task = task;
    }

    /**
     * The task as it was at the last check.
     *
     * @return the task
     */
    public Task task() {
        return task;
    }
}
