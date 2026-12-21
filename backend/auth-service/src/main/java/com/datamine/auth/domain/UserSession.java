package com.datamine.auth.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * One sign-in: a browser (or another client) that renews its access tokens with a refresh token. The refresh token
 * itself is never stored; it names this session and its {@link #generation}, and is signed (see
 * {@code RefreshTokens}). Each renewal moves to the next generation.
 */
@Entity
@Table(name = "user_session")
public class UserSession {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** The generation of the refresh token that renews now; the one before still does for a few seconds. */
    @Column(nullable = false)
    private int generation;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    /** The sign-in or the last renewal. */
    @Column(nullable = false)
    private Instant lastUsedAt;

    /** When the generation last moved on. */
    @Column(nullable = false)
    private Instant rotatedAt;

    /** The latest the session can last, however often it is renewed. */
    @Column(nullable = false)
    private Instant expiresAt;

    /** The browser's User-Agent at the sign-in, to tell sessions apart. */
    @Column(length = 400)
    private String userAgent;

    /** The client's address at the last use. */
    @Column(length = 64)
    private String address;

    protected UserSession() {}

    public UserSession(Long userId, Instant now, Duration maxAge, String userAgent, String address) {
        this.id = UUID.randomUUID().toString();
        this.userId = userId;
        this.generation = 1;
        this.createdAt = now;
        this.lastUsedAt = now;
        this.rotatedAt = now;
        this.expiresAt = now.plus(maxAge);
        this.userAgent = userAgent;
        this.address = address;
    }

    /** Ended by age: not used for {@code idle}, or past its maximum age. */
    public boolean isExpired(Instant now, Duration idle) {
        return !now.isBefore(expiresAt) || !now.isBefore(lastUsedAt.plus(idle));
    }

    /** Until when the session lasts if it is not used again. */
    public Instant endsAt(Duration idle) {
        Instant idleEnd = lastUsedAt.plus(idle);
        return idleEnd.isBefore(expiresAt) ? idleEnd : expiresAt;
    }

    /** Moves to the next generation. */
    public void rotate(Instant now, String address) {
        generation++;
        rotatedAt = now;
        used(now, address);
    }

    /** A renewal that keeps the generation (the one before was presented again within the grace period). */
    public void used(Instant now, String address) {
        lastUsedAt = now;
        if (address != null) this.address = address;
    }

    public String getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public int getGeneration() {
        return generation;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getRotatedAt() {
        return rotatedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public String getAddress() {
        return address;
    }
}
