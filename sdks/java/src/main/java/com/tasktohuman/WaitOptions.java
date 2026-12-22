package com.tasktohuman;

import java.time.Duration;

/**
 * How {@link TaskToHuman#waitForDecision(String, WaitOptions)} waits.
 *
 * @param timeout how long to wait in all
 * @param initialInterval the first wait between checks
 * @param maxInterval waits double up to this
 */
public record WaitOptions(Duration timeout, Duration initialInterval, Duration maxInterval) {
    /** 10 minutes in all, checking after 5 seconds and then up to every 60 seconds. */
    public static final WaitOptions DEFAULT =
            new WaitOptions(Duration.ofMinutes(10), Duration.ofSeconds(5), Duration.ofSeconds(60));

    /** Checks the values. */
    public WaitOptions {
        if (timeout.isNegative() || initialInterval.isNegative() || initialInterval.isZero()
                || maxInterval.isNegative() || maxInterval.isZero()) {
            throw new IllegalArgumentException("WaitOptions: the timeout must be >= 0 and the intervals > 0.");
        }
    }

    /**
     * The default intervals with another total time.
     *
     * @param timeout how long to wait in all
     * @return the options
     */
    public static WaitOptions timeout(Duration timeout) {
        return new WaitOptions(timeout, DEFAULT.initialInterval, DEFAULT.maxInterval);
    }
}
