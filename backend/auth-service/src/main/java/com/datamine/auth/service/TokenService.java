package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
import com.datamine.common.config.DatamineProperties;
import com.datamine.common.security.JwtClaims;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** Issues the signed access tokens every service verifies. */
@Service
public class TokenService {

    public record IssuedToken(String value, long expiresInSeconds) {}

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

    public IssuedToken issue(UserAccount user) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .id(UUID.randomUUID().toString())
                .issuer(datamineProperties.getSecurity().getIssuer())
                .subject(user.getUsername())
                .issuedAt(now)
                .expiresAt(now.plus(authProperties.tokenTtl()))
                .claim(JwtClaims.USER_ID, user.getId())
                .claim(JwtClaims.FULL_NAME, user.getFullName())
                .claim(
                        JwtClaims.ROLES,
                        user.getRoles().stream().map(Role::getName).sorted().toList())
                .claim(
                        JwtClaims.PERMISSIONS,
                        user.permissions().stream().map(Enum::name).sorted().toList())
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, authProperties.tokenTtl().toSeconds());
    }
}
