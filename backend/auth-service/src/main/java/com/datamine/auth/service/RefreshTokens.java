package com.datamine.auth.service;

import com.datamine.common.config.DatamineProperties;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;

/**
 * Refresh tokens: {@code <session id>.<generation>.<signature>}, the signature an HMAC-SHA256 with a key of their
 * own, derived from the JWT secret. Nothing secret is stored: a stolen copy of the sessions table renews nothing, and
 * the same session and generation always give the same token, so two renewals that race get the same answer.
 */
@Component
public class RefreshTokens {

    /** The session id and the generation a valid token names. */
    public record Parsed(String sessionId, int generation) {}

    private static final Base64.Encoder ENCODE = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODE = Base64.getUrlDecoder();
    private static final int MAX_LENGTH = 200;

    private final SecretKeySpec key;

    public RefreshTokens(DatamineProperties properties) {
        byte[] secret = properties.getSecurity().getJwtSecret().getBytes(StandardCharsets.UTF_8);
        // a key of its own: a refresh token is never a valid access token signature, nor the other way round
        this.key = new SecretKeySpec(
                hmac(new SecretKeySpec(secret, "HmacSHA256"), "datamine refresh tokens v1"), "HmacSHA256");
    }

    public String create(String sessionId, int generation) {
        String body = sessionId + "." + generation;
        return body + "." + ENCODE.encodeToString(hmac(key, body));
    }

    /** The session and generation of a token signed here; empty for anything else. */
    public Optional<Parsed> verify(String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_LENGTH) return Optional.empty();
        int first = token.indexOf('.');
        int last = token.lastIndexOf('.');
        if (first <= 0 || last <= first + 1 || last == token.length() - 1) return Optional.empty();
        String body = token.substring(0, last);
        byte[] given;
        try {
            given = DECODE.decode(token.substring(last + 1));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (!MessageDigest.isEqual(hmac(key, body), given)) return Optional.empty();
        try {
            return Optional.of(
                    new Parsed(token.substring(0, first), Integer.parseInt(token.substring(first + 1, last))));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static byte[] hmac(SecretKeySpec key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }
}
