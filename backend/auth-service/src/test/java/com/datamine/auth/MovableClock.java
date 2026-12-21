package com.datamine.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** The service's clock in tests: the real time plus however far the test moved it (it never goes back). */
final class MovableClock extends Clock {

    private volatile Duration ahead = Duration.ZERO;
    private volatile Instant stoppedAt;

    /** Stops the clock where it is, until {@link #restart()}: what happens meanwhile happens at the same instant. */
    void stop() {
        stoppedAt = instant();
    }

    void restart() {
        stoppedAt = null;
    }

    void moveTo(Instant at) {
        Duration needed = Duration.between(Instant.now(), at);
        if (needed.compareTo(ahead) > 0) ahead = needed;
    }

    void moveBy(Duration duration) {
        ahead = ahead.plus(duration);
    }

    @Override
    public Instant instant() {
        Instant stopped = stoppedAt;
        return stopped != null ? stopped : Instant.now().plus(ahead);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }
}
