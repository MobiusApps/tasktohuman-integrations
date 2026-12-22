package com.tasktohuman;

import java.time.Duration;

/** Waits between retries and between the checks of waitForDecision. Replace it in tests so nothing really waits. */
@FunctionalInterface
public interface Sleeper {
    /**
     * Waits.
     *
     * @param duration how long
     * @throws InterruptedException when the thread was interrupted
     */
    void sleep(Duration duration) throws InterruptedException;
}
