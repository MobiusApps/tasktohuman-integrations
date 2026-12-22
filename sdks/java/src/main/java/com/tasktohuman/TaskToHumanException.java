package com.tasktohuman;

/**
 * What every exception of the SDK extends. None of them carries the request, a key, a token or a sign-in code. Wrong
 * arguments are an {@link IllegalArgumentException} instead, thrown before anything is sent.
 */
public class TaskToHumanException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private String idempotencyKey;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param message what happened
     */
    public TaskToHumanException(String message) {
        super(message);
    }

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param message what happened
     * @param cause why, or null
     */
    public TaskToHumanException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * On exceptions of createTask: the Idempotency-Key of the call. Try again with the same key and the task can never
     * be created twice.
     *
     * @return the key, or null on exceptions of other calls
     */
    public final String idempotencyKey() {
        return idempotencyKey;
    }

    /**
     * The SDK calls this when createTask fails. Public so that your tests can.
     *
     * @param idempotencyKey the key of the call
     */
    public final void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }
}
