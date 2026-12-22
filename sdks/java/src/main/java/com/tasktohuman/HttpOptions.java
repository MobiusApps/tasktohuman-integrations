package com.tasktohuman;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * How the SDK sends its requests: the connection, the timeout, the retries and the clock. Build it once and give the
 * same options to {@link TaskToHuman} and {@link OAuthClient}. It holds no credentials.
 */
public final class HttpOptions {
    final HttpTransport transport;
    final Duration timeout;
    final int maxRetries;
    final Clock clock;
    final Sleeper sleeper;

    private HttpOptions(Builder builder) {
        transport = builder.transport == null ? JdkHttpTransport.shared() : builder.transport;
        timeout = builder.timeout;
        maxRetries = builder.maxRetries;
        clock = builder.clock;
        sleeper = builder.sleeper;
    }

    /**
     * The defaults: one JDK HTTP client shared by everything that brings none, 30 seconds per request, 2 retries.
     *
     * @return the options
     */
    public static HttpOptions defaults() {
        return builder().build();
    }

    /**
     * Starts from the defaults.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /** Builds {@link HttpOptions}. */
    public static final class Builder {
        private HttpTransport transport;
        private Duration timeout = Duration.ofSeconds(30);
        private int maxRetries = 2;
        private Clock clock = Clock.systemUTC();
        private Sleeper sleeper = duration -> Thread.sleep(duration.toMillis());

        private Builder() {}

        /**
         * Sends every request through your own transport. Replaces {@link #httpClient}.
         *
         * @param transport the transport
         * @return this builder
         */
        public Builder transport(HttpTransport transport) {
            this.transport = Objects.requireNonNull(transport, "transport");
            return this;
        }

        /**
         * Sends every request with your own JDK client. The same as {@code transport(new JdkHttpTransport(client))}.
         *
         * @param client the client; it must not follow redirects (the JDK's default)
         * @return this builder
         */
        public Builder httpClient(HttpClient client) {
            return transport(new JdkHttpTransport(client));
        }

        /**
         * The time each attempt may take, not the whole call: a retried call can take longer.
         *
         * @param timeout more than zero; default 30 seconds
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            if (timeout.toMillis() <= 0) {
                throw new IllegalArgumentException("HttpOptions: timeout must be at least a millisecond.");
            }
            this.timeout = timeout;
            return this;
        }

        /**
         * How often the SDK sends a failed request again.
         *
         * @param maxRetries retries after the first attempt; default 2, and 0 turns the SDK's retries off
         * @return this builder
         */
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("HttpOptions: maxRetries must be >= 0.");
            }
            this.maxRetries = maxRetries;
            return this;
        }

        /**
         * The clock for waitForDecision and token expiry.
         *
         * @param clock the clock
         * @return this builder
         */
        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        /**
         * How to wait between retries and between checks.
         *
         * @param sleeper the sleeper; default {@link Thread#sleep(long)}
         * @return this builder
         */
        public Builder sleeper(Sleeper sleeper) {
            this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
            return this;
        }

        /**
         * Builds the options.
         *
         * @return the options
         */
        public HttpOptions build() {
            return new HttpOptions(this);
        }
    }
}
