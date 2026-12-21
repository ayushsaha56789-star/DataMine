package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.domain.UserSession;
import com.datamine.auth.dto.AuthDtos.LoginResponse;
import com.datamine.auth.dto.AuthDtos.UserProfile;
import com.datamine.auth.dto.SessionDtos.SessionDto;
import com.datamine.auth.dto.SessionDtos.SessionStatus;
import com.datamine.auth.repository.UserRepository;
import com.datamine.auth.repository.UserSessionRepository;
import com.datamine.auth.web.ClientInfo;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.web.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Sign-in sessions. Signing in starts one; the browser renews its access token with the session's refresh token,
 * which moves to the next generation each time; the session ends when its user signs out or ends it, when an
 * administrator does, or with the changes that end every session of a user (disabled, deleted, a new password).
 * A refresh token used again after it was replaced, past a few seconds of grace, ends its session: someone else has
 * a copy.
 */
@Service
public class SessionService {

    static final String LOGOUT = "LOGOUT";
    static final String SESSION_END = "SESSION_END";
    static final String SESSIONS_END_OTHERS = "SESSIONS_END_OTHERS";
    static final String SESSION_REUSE = "SESSION_REUSE";

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    /** What a sign-in or a renewal gives: the body for the client, and the refresh token for its cookie. */
    public record Issued(LoginResponse body, String refreshToken, Duration cookieMaxAge) {}

    private final UserSessionRepository sessions;
    private final UserRepository users;
    private final TokenService tokens;
    private final RefreshTokens refreshTokens;
    private final AuthProperties properties;
    private final AuditLogger audit;
    private final Clock clock;

    public SessionService(
            UserSessionRepository sessions,
            UserRepository users,
            TokenService tokens,
            RefreshTokens refreshTokens,
            AuthProperties properties,
            AuditLogger audit,
            Clock clock) {
        this.sessions = sessions;
        this.users = users;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
    }

    /** A new session for a user who just proved who they are. */
    @Transactional
    public Issued start(UserAccount user, ClientInfo client) {
        Instant now = clock.instant();
        UserSession session = sessions.save(
                new UserSession(user.getId(), now, properties.sessionMax(), client.userAgent(), client.address()));
        return issue(user, session, now);
    }

    /**
     * A new access token and the session's next refresh token. The refresh token before the current one still works
     * within the grace period and gets the same answer as the renewal that replaced it (a reply that was lost, two
     * tabs at the same moment); later, or older still, it ends the session.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Issued refresh(String refreshToken, ClientInfo client) {
        Instant now = clock.instant();
        RefreshTokens.Parsed token = refreshTokens.verify(refreshToken).orElseThrow(SessionService::notSignedIn);
        UserSession session = sessions.findById(token.sessionId()).orElseThrow(SessionService::ended);
        UserAccount user = users.findById(session.getUserId()).orElse(null);
        if (user == null || !user.isEnabled() || session.isExpired(now, properties.sessionIdle())) {
            sessions.delete(session);
            throw ended();
        }
        int current = session.getGeneration();
        if (token.generation() == current) {
            session.rotate(now, client.address());
        } else if (token.generation() == current - 1
                && !now.isAfter(session.getRotatedAt().plus(properties.refreshGrace()))) {
            session.used(now, client.address());
        } else {
            sessions.delete(session);
            audit.record(
                    user.getUsername(),
                    SESSION_REUSE,
                    user.getUsername(),
                    "A replaced sign-in was used again (from " + orUnknown(client.address())
                            + "); the session was ended",
                    AuditOutcome.FAILURE);
            log.warn(
                    "Ended a session of {}: its refresh token of generation {} was used after generation {} replaced it",
                    user.getUsername(),
                    token.generation(),
                    current);
            throw ApiException.unauthorized(
                    "This session was ended because its sign-in was used twice. Please sign in again.");
        }
        return issue(user, session, now);
    }

    /** Signing out: ends the session the refresh token belongs to; nothing happens for a token that is not valid. */
    @Transactional
    public void signOut(String refreshToken) {
        refreshTokens
                .verify(refreshToken)
                .flatMap(t -> sessions.findById(t.sessionId()))
                .ifPresent(session -> {
                    sessions.delete(session);
                    String username = users.findById(session.getUserId())
                            .map(UserAccount::getUsername)
                            .orElse("unknown");
                    audit.record(username, LOGOUT, username, null, AuditOutcome.SUCCESS);
                });
    }

    /** The user's sessions that are still on, the most recently used first. */
    @Transactional(readOnly = true)
    public List<SessionDto> list(Long userId, String currentSessionId) {
        Instant now = clock.instant();
        return sessions.findByUserIdOrderByLastUsedAtDesc(userId).stream()
                .filter(s -> !s.isExpired(now, properties.sessionIdle()))
                .map(s -> SessionDto.from(s, currentSessionId, properties.sessionIdle()))
                .toList();
    }

    /** Ends one of the user's own sessions. */
    @Transactional
    public void endOwn(UserAccount user, String sessionId) {
        UserSession session = sessions.findById(sessionId)
                .filter(s -> s.getUserId().equals(user.getId()))
                .orElseThrow(() -> ApiException.notFound("Session", sessionId));
        sessions.delete(session);
        audit.success(SESSION_END, user.getUsername(), "From " + orUnknown(session.getAddress()));
    }

    /** "Sign out everywhere else": every session of the user but this one. */
    @Transactional
    public int endOthers(UserAccount user, String keepSessionId) {
        int ended = keepSessionId == null
                ? sessions.deleteByUser(user.getId())
                : sessions.deleteByUserExcept(user.getId(), keepSessionId);
        audit.success(SESSIONS_END_OTHERS, user.getUsername(), ended + (ended == 1 ? " session" : " sessions"));
        return ended;
    }

    /** Ends every session of a user (disabled, deleted, a new password set by an administrator). */
    @Transactional
    public int endAll(Long userId) {
        return sessions.deleteByUser(userId);
    }

    /** Ends every session of a user but one (their own new password: the session that set it stays). */
    @Transactional
    public int endAllBut(Long userId, String keepSessionId) {
        return keepSessionId == null
                ? sessions.deleteByUser(userId)
                : sessions.deleteByUserExcept(userId, keepSessionId);
    }

    /** For the gateway: the session if it is still on and its user enabled, with the version tokens must carry. */
    @Transactional(readOnly = true)
    public Optional<SessionStatus> status(String sessionId) {
        Instant now = clock.instant();
        return sessions.findById(sessionId)
                .filter(s -> !s.isExpired(now, properties.sessionIdle()))
                .flatMap(s -> users.findById(s.getUserId())
                        .filter(UserAccount::isEnabled)
                        .map(u -> new SessionStatus(s.getId(), u.getId(), u.getTokenVersion())));
    }

    /** Sessions still on, per user (for the users list). */
    @Transactional(readOnly = true)
    public Map<Long, Long> activeCounts(List<Long> userIds) {
        Instant now = clock.instant();
        return sessions.activeCounts(userIds, now, now.minus(properties.sessionIdle()));
    }

    /** Deletes the sessions that ended by age. */
    @Scheduled(fixedDelayString = "${datamine.auth.session-purge-interval:10m}", initialDelayString = "1m")
    @Transactional
    public void purge() {
        Instant now = clock.instant();
        int deleted = sessions.deleteExpired(now, now.minus(properties.sessionIdle()));
        if (deleted > 0) log.debug("Deleted {} sessions that ended by age", deleted);
    }

    private Issued issue(UserAccount user, UserSession session, Instant now) {
        Instant sessionEnd = session.endsAt(properties.sessionIdle());
        TokenService.IssuedToken token = tokens.issue(user, session.getId(), session.getExpiresAt());
        return new Issued(
                new LoginResponse(token.value(), "Bearer", token.expiresInSeconds(), UserProfile.from(user)),
                refreshTokens.create(session.getId(), session.getGeneration()),
                Duration.between(now, sessionEnd));
    }

    private static ApiException notSignedIn() {
        return ApiException.unauthorized("Please sign in to continue");
    }

    private static ApiException ended() {
        return ApiException.unauthorized("Your session has ended. Please sign in again.");
    }

    private static String orUnknown(String address) {
        return address == null ? "an unknown address" : address;
    }
}
