package com.tasktohuman.examples;

import com.tasktohuman.HttpTransport;
import com.tasktohuman.TransportRequest;
import com.tasktohuman.TransportResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;

// README
/** Sends every request through a Resilience4j circuit breaker. */
public final class CircuitBreakerTransport implements HttpTransport {
    private final HttpTransport next;
    private final CircuitBreaker breaker;

    public CircuitBreakerTransport(HttpTransport next, CircuitBreaker breaker) {
        this.next = next;
        this.breaker = breaker;
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
        try {
            return breaker.executeCallable(() -> next.send(request));
        } catch (IOException | InterruptedException | RuntimeException e) {
            throw e; // CallNotPermittedException (the circuit is open) reaches your code as it is.
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
// README end
