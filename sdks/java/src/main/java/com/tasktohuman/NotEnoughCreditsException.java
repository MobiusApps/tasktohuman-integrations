package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * 402 {@code not_enough_credits}: the organization's credits cannot cover the most this task could cost, so it was not
 * created. Not retried: buy a credit pack or turn on automatic buying in the app (Plan &gt; Credits), then try again
 * with the same idempotency key.
 */
public final class NotEnoughCreditsException extends LimitReachedException {
    private static final long serialVersionUID = 1L;

    NotEnoughCreditsException(Problem problem, JsonNode document, Duration retryAfter) {
        super(message(problem), problem, document, retryAfter);
    }

    private static String message(Problem problem) {
        String counts = "";
        if (problem.needed() != null && problem.available() != null) {
            counts = " It needs " + problem.needed() + " credits; " + problem.available() + " are free";
            if (problem.held() != null && problem.held() != 0) {
                counts += " and " + problem.held() + " are held by open tasks";
            }
            counts += ".";
        }
        return summary(problem) + counts + " Not retried: buy a credit pack or turn on automatic buying in the app "
                + "(Plan > Credits), then retry with the same idempotency key.";
    }

    /**
     * The credits the task would hold (the most it could cost).
     *
     * @return the number, or null
     */
    public Integer needed() {
        return problem().needed();
    }

    /**
     * The organization's free credits now.
     *
     * @return the number, or null
     */
    public Integer available() {
        return problem().available();
    }

    /**
     * The credits open tasks hold now; they come back as those tasks end.
     *
     * @return the number, or null
     */
    public Integer held() {
        return problem().held();
    }

    /**
     * Why no credits were bought for it: {@code no_credits}, {@code auto_buy_off}, {@code spending_cap},
     * {@code top_up_failed} or {@code purchases_disabled}. Other values may be added later.
     *
     * @return the reason, or null
     */
    public String reason() {
        return problem().reason();
    }

    /**
     * Whether automatic buying is on for the organization.
     *
     * @return true, false, or null when the API did not say
     */
    public Boolean autoBuy() {
        return problem().autoBuy();
    }
}
