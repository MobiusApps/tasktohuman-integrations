package com.tasktohuman;

/** {@link CallbackVerifier} refused a callback. Answer it with 400 and do not act on it. */
public final class SignatureVerificationException extends TaskToHumanException {
    private static final long serialVersionUID = 1L;

    /** Why a callback was refused. */
    public enum Reason {
        /** There is no TTH-Signature header. */
        MISSING_HEADER,
        /** The header does not have the documented form. */
        MALFORMED_HEADER,
        /** The callback was signed too long ago, or your clock is wrong. */
        TIMESTAMP_OUT_OF_TOLERANCE,
        /** The body was changed or signed with another secret. */
        NO_MATCHING_SIGNATURE
    }

    private final Reason reason;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param reason why the callback was refused
     */
    public SignatureVerificationException(Reason reason) {
        super("The callback's TTH-Signature was refused: " + reason.name().toLowerCase(java.util.Locale.ROOT) + ".");
        this.reason = reason;
    }

    /**
     * Why it was refused.
     *
     * @return the reason
     */
    public Reason reason() {
        return reason;
    }
}
