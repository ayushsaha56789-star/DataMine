package com.datamine.auth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * Wrong passwords in a row for one user name (as typed, also one no account has) from one client address, and when
 * that name may try again from there.
 */
@Entity
@Table(name = "sign_in_failure")
@IdClass(SignInFailure.Key.class)
public class SignInFailure implements Persistable<SignInFailure.Key> {

    @Id
    @Column(length = 50)
    private String username;

    @Id
    @Column(length = 64)
    private String address;

    @Column(nullable = false)
    private int failures;

    @Column(nullable = false)
    private Instant lastFailureAt;

    @Column(nullable = false)
    private Instant nextAttemptAt;

    /**
     * A row made here is inserted, never merged: if another attempt has just made the same one, saving it fails on
     * the key instead of overwriting that attempt's count.
     */
    @Transient
    private boolean isNew;

    protected SignInFailure() {}

    public SignInFailure(String username, String address) {
        this.username = username;
        this.address = address;
        this.isNew = true;
    }

    @PostLoad
    @PostPersist
    void stored() {
        isNew = false;
    }

    @Override
    public Key getId() {
        return new Key(username, address);
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    /** One more wrong password; the next attempt from here waits {@code wait}. Returns how many in a row. */
    public int failed(Instant now, Duration wait) {
        // The columns keep microseconds, and a database rounds what is finer: half a microsecond up would make "no
        // wait" a wait for attempts at the same instant. Truncated here, nothing is left to round.
        Instant at = now.truncatedTo(ChronoUnit.MICROS);
        failures++;
        lastFailureAt = at;
        nextAttemptAt = at.plus(wait);
        return failures;
    }

    public String getUsername() {
        return username;
    }

    public String getAddress() {
        return address;
    }

    public int getFailures() {
        return failures;
    }

    public Instant getLastFailureAt() {
        return lastFailureAt;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    /** The table's key: a user name and an address. */
    public static class Key implements Serializable {

        private String username;
        private String address;

        protected Key() {}

        public Key(String username, String address) {
            this.username = username;
            this.address = address;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(username, k.username) && Objects.equals(address, k.address);
        }

        @Override
        public int hashCode() {
            return Objects.hash(username, address);
        }
    }
}
