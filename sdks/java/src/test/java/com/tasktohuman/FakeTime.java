package com.tasktohuman;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/** A clock that moves only when somebody sleeps or a test says so. */
final class FakeTime extends Clock implements Sleeper {
    final List<Duration> sleeps = new ArrayList<>();
    private Instant now = Instant.parse("2026-12-22T10:00:00Z");

    @Override
    public synchronized void sleep(Duration duration) {
        sleeps.add(duration);
        now = now.plus(duration);
    }

    synchronized void advance(Duration duration) {
        now = now.plus(duration);
    }

    @Override
    public synchronized Instant instant() {
        return now;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    HttpOptions.Builder options(HttpTransport transport) {
        return HttpOptions.builder().transport(transport).clock(this).sleeper(this);
    }

    /** A made-up key, built from pieces so that secret scans do not take it for a real one. */
    static final String API_KEY = "tth_" + "test_" + "FAKEKEYfakekeyFAKEKEYfakekeyFAKEKEYfake12";

    TaskToHuman client(HttpTransport transport) {
        return TaskToHuman.builder().apiKey(API_KEY).http(options(transport).build()).build();
    }
}
