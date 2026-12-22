package com.tasktohuman;

import java.io.IOException;

/**
 * Sends one HTTP request. Everything the SDK sends goes through it, so this is where your own HTTP client, proxy,
 * circuit breaker, metrics or test fake goes. It is called from any thread that uses the SDK, at the same time.
 *
 * <p>An implementation must:
 * <ul>
 *   <li>return every answer, whatever its status (a 404 or a 500 is an answer, not an exception);
 *   <li>not follow redirects: that could send your credentials to another host;
 *   <li>throw {@link IOException} when no answer arrived. The SDK may then send the request again;
 *       {@link java.net.http.HttpTimeoutException} and {@link java.net.SocketTimeoutException} are reported as timeouts.
 * </ul>
 *
 * <p>A {@link RuntimeException} (such as an open circuit breaker's) is never retried and reaches the caller as it is.
 */
@FunctionalInterface
public interface HttpTransport {
    /**
     * Sends the request and reads the whole answer.
     *
     * @param request the request
     * @return the answer
     * @throws IOException when no complete answer arrived
     * @throws InterruptedException when the calling thread was interrupted
     */
    TransportResponse send(TransportRequest request) throws IOException, InterruptedException;
}
