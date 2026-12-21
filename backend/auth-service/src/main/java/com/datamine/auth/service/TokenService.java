package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
import com.datamine.common.config.DatamineProperties;
import com.datamine.common.security.JwtClaims;
import com.datamine.common.security.Permission;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;

/** Issues the signed access tokens every service verifies, each tied to a sign-in session. */
@Service
public class TokenService {

    public record IssuedToken(String value, long expiresInSeconds) {}

    /** How long a token for a service acting for a user lasts. */
    public static final Duration RUN_AS_TTL = Duration.ofMinutes(1);

    private final JwtEncoder encoder;
    private final AuthProperties authProperties;
    private final DatamineProperties datamineProperties;
    private final Clock clock;

    public TokenService(
            JwtEncoder encoder, AuthProperties authProperties, DatamineProperties datamineProperties, Clock clock) {
        this.encoder = encoder;
        this.authProperties = authProperties;
        this.datamineProperties = datamineProperties;
        this.clock = clock;
    }

    /**
     * An access token of the given session: valid for {@code datamine.auth.token-ttl}, or until {@code sessionEnd} if
     * that comes first, with the user's current token version.
     */
    public IssuedToken issue(UserAccount user, String sessionId, Instant sessionEnd) {
        Instant now = clock.instant();
        Instant expires = now.plus(authProperties.tokenTtl());
        if (sessionEnd.isBefore(expires)) expires = sessionEnd;
        if (!expires.isAfter(now)) expires = now.plusSeconds(1);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .id(UUID.randomUUID().toString())
                .issuer(datamineProperties.getSecurity().getIssuer())
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(expires)
                .claim(JwtClaims.USER_ID, user.getId())
                .claim(JwtClaims.FULL_NAME, user.getFullName())
                .claim(
                        JwtClaims.ROLES,
                        user.getRoles().stream().map(Role::getName).sorted().toList())
                .claim(
                        JwtClaims.PERMISSIONS,
                        user.permissions().stream().map(Enum::name).sorted().toList())
                .claim(JwtClaims.SESSION_ID, sessionId)
                .claim(JwtClaims.TOKEN_VERSION, user.getTokenVersion())
                .claims(c -> {
                    if (user.isMustChangePassword()) c.put(JwtClaims.MUST_CHANGE_PASSWORD, true);
                })
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, Duration.between(now, expires).toSeconds());
    }

    /**
     * A token for a DataMine service acting for {@code user} (a scheduled run): one minute, only the given
     * permissions, and marked with what it is for ({@link JwtClaims#RUN_AS}), so only internal endpoints take it.
     */
    public IssuedToken issueRunAs(UserAccount user, Collection<Permission> permissions, String purpose) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .id(UUID.randomUUID().toString())
                .issuer(datamineProperties.getSecurity().getIssuer())
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(now.plus(RUN_AS_TTL))
                .claim(JwtClaims.USER_ID, user.getId())
                .claim(JwtClaims.FULL_NAME, user.getFullName())
                .claim(
                        JwtClaims.ROLES,
                        user.getRoles().stream().map(Role::getName).sorted().toList())
                .claim(
                        JwtClaims.PERMISSIONS,
                        permissions.stream().map(Enum::name).sorted().toList())
                .claim(JwtClaims.RUN_AS, purpose)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, RUN_AS_TTL.toSeconds());
    }
}
