package com.tasktohuman;

/**
 * The request got no answer: a network failure, a timeout, a refused redirect or an interrupted thread (whose
 * interrupt flag is set again). The cause has the detail.
 */
public final class ApiConnectionException extends TaskToHumanException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param message what happened
     * @param cause the network failure, or null
     */
    public ApiConnectionException(String message, Throwable cause) {
        super(message, cause);
    }
}
