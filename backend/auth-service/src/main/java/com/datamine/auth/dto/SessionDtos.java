package com.datamine.auth.dto;

import com.datamine.auth.domain.UserSession;

import java.time.Duration;
import java.time.Instant;

/** Sign-in sessions: where someone is signed in. */
public final class SessionDtos {

    private SessionDtos() {}

    /**
     * One session of the signed-in user.
     *
     * @param current   the session of this request
     * @param userAgent the browser's User-Agent at the sign-in (the UI makes it readable)
     * @param address   the client's address at the last use
     * @param endsAt    when it ends if it is not used again
     */
    public record SessionDto(
            String id,
            boolean current,
            Instant createdAt,
            Instant lastUsedAt,
            Instant endsAt,
            String userAgent,
            String address) {

        public static SessionDto from(UserSession s, String currentId, Duration idle) {
            return new SessionDto(
                    s.getId(),
                    s.getId().equals(currentId),
                    s.getCreatedAt(),
                    s.getLastUsedAt(),
                    s.endsAt(idle),
                    s.getUserAgent(),
                    s.getAddress());
        }
    }

    /** How many sessions an action ended. */
    public record EndedSessions(int ended) {}

    /**
     * For the gateway: a session that is still on, its user, and the token version its tokens must carry.
     */
    public record SessionStatus(String sessionId, Long userId, int tokenVersion) {}
}
