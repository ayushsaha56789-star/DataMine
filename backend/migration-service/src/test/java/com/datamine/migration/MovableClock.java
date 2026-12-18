package com.datamine.migration;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** The service's clock in tests: the real time plus however far the test moved it (it never goes back). */
final class MovableClock extends Clock {

    private volatile Duration ahead = Duration.ZERO;

    void moveTo(Instant at) {
        Duration needed = Duration.between(Instant.now(), at);
        if (needed.compareTo(ahead) > 0) ahead = needed;
    }

    void moveBy(Duration duration) {
        ahead = ahead.plus(duration);
    }

    @Override
    public Instant instant() {
        return Instant.now().plus(ahead);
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
