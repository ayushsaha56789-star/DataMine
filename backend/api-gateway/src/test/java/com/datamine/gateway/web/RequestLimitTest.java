package com.datamine.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.time.Duration;

/** The buckets behind the gateway's limits, on a clock the test moves. */
class RequestLimitTest {

    private long now = 1_000_000_000L;

    @Test
    void theLimitAtOnceThenOneMoreAsEachShareOfTheMinutePasses() {
        RequestLimit limit = new RequestLimit(6, () -> now); // one every 10 s
        for (int i = 0; i < 6; i++) assertThat(limit.take("ada")).isZero();
        assertThat(limit.take("ada")).isCloseTo(Duration.ofSeconds(10), Duration.ofMillis(1));

        move(Duration.ofSeconds(4));
        assertThat(limit.take("ada")).isCloseTo(Duration.ofSeconds(6), Duration.ofMillis(1));
        move(Duration.ofSeconds(6));
        assertThat(limit.take("ada")).isZero();
        assertThat(limit.take("ada")).isCloseTo(Duration.ofSeconds(10), Duration.ofMillis(1));

        // every key has its own
        assertThat(limit.take("bob")).isZero();

        // after a quiet while, full again but no fuller
        move(Duration.ofMinutes(5));
        for (int i = 0; i < 6; i++) assertThat(limit.take("ada")).isZero();
        assertThat(limit.take("ada")).isPositive();
    }

    @Test
    void zeroIsNoLimit() {
        RequestLimit off = new RequestLimit(0, () -> now);
        assertThat(off.isOff()).isTrue();
        for (int i = 0; i < 1000; i++) assertThat(off.take("ada")).isZero();
    }

    private void move(Duration by) {
        now += by.toNanos();
    }
}
