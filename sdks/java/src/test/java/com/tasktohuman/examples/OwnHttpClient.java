package com.tasktohuman.examples;

import com.tasktohuman.HttpOptions;
import com.tasktohuman.JdkHttpTransport;
import com.tasktohuman.TaskToHuman;
import com.tasktohuman.TransportResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;

final class OwnHttpClient {
    private OwnHttpClient() {}

    static TaskToHuman build(String apiKey) {
// README
HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .proxy(ProxySelector.of(new InetSocketAddress("proxy.internal", 3128)))
        .build(); // also: executor, sslContext, version

CircuitBreaker breaker = CircuitBreaker.of("tasktohuman", CircuitBreakerConfig.custom()
        // An HTTP answer is not an exception, so say which answers are failures.
        .recordResult(answer -> answer instanceof TransportResponse response && response.status() >= 500)
        .ignoreExceptions(InterruptedException.class)
        .build());

HttpOptions http = HttpOptions.builder()
        .transport(new CircuitBreakerTransport(new JdkHttpTransport(httpClient), breaker))
        .timeout(Duration.ofSeconds(10))
        .maxRetries(0) // only if your own policy retries
        .build();

TaskToHuman tth = TaskToHuman.builder().apiKey(apiKey).http(http).build();
// README end
        return tth;
    }
}
