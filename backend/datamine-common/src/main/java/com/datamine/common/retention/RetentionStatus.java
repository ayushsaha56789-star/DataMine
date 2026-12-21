package com.datamine.common.retention;

import java.time.Instant;
import java.util.List;

/**
 * A service's retention settings and its last clean-up, for the System page.
 *
 * @param service       the service
 * @param at            the time of day of the nightly clean-up, or null when only administrators start them
 * @param zone          the time zone of {@code at}
 * @param next          when the next clean-up runs by itself, or null
 * @param archive       whether removed records are archived first
 * @param archiveFolder where this service writes its archives (on the computer or in the container it runs in)
 * @param running       a clean-up is running now
 * @param rules         each kind of record, and how long it is kept
 * @param last          the last clean-up since the service started, or null
 */
public record RetentionStatus(
        String service,
        String at,
        String zone,
        Instant next,
        boolean archive,
        String archiveFolder,
        boolean running,
        List<Rule> rules,
        Retention.RetentionRun last) {

    /**
     * @param setting     the environment variable that sets it
     * @param keep        for people: "365 days", "forever"
     * @param keepSeconds the same in seconds, or null for ever
     */
    public record Rule(String name, String label, String setting, String keep, Long keepSeconds) {}
}
