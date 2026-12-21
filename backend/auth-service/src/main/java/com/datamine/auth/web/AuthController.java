package com.datamine.auth.web;

import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.dto.AuthDtos.ChangePasswordRequest;
import com.datamine.auth.dto.AuthDtos.LoginRequest;
import com.datamine.auth.dto.AuthDtos.LoginResponse;
import com.datamine.auth.dto.AuthDtos.ProfileUpdateRequest;
import com.datamine.auth.dto.AuthDtos.UserProfile;
import com.datamine.auth.dto.SessionDtos.EndedSessions;
import com.datamine.auth.dto.SessionDtos.SessionDto;
import com.datamine.auth.service.AuthService;
import com.datamine.auth.service.SessionService;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Sign-in, renewal and sign-out (public: the refresh cookie is the credential), and the signed-in user's own
 * profile, password and sessions.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final SessionService sessions;
    private final RefreshCookie cookie;

    public AuthController(AuthService authService, SessionService sessions, RefreshCookie cookie) {
        this.authService = authService;
        this.sessions = sessions;
        this.cookie = cookie;
    }

    /** The access token in the body (as before), and the session's refresh token in an HttpOnly cookie. */
    @PostMapping("/login")
    public LoginResponse login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http, HttpServletResponse response) {
        ClientInfo client = ClientInfo.of(http);
        return withCookie(authService.login(request, client), client, response);
    }

    /** A new access token for the session in the cookie, and the cookie's next refresh token. */
    @PostMapping("/refresh")
    public LoginResponse refresh(
            @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken,
            HttpServletRequest http,
            HttpServletResponse response) {
        ClientInfo client = ClientInfo.of(http);
        try {
            return withCookie(sessions.refresh(refreshToken, client), client, response);
        } catch (ApiException e) {
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.clear(client));
            throw e;
        }
    }

    /** Ends the session in the cookie and removes the cookie. Works with no access token, or an expired one. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(
            @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken,
            HttpServletRequest http,
            HttpServletResponse response) {
        sessions.signOut(refreshToken);
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.clear(ClientInfo.of(http)));
    }

    @GetMapping("/me")
    public UserProfile me() {
        return authService.me();
    }

    @PutMapping("/me")
    public UserProfile updateMe(@Valid @RequestBody ProfileUpdateRequest request) {
        return authService.updateMe(request);
    }

    /**
     * The other sessions end; this one stays and must renew its token (also to lose the need to change the password,
     * which the token carries).
     */
    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@Valid @RequestBody ChangePasswordRequest request, HttpServletRequest http) {
        authService.changePassword(request, ClientInfo.of(http));
    }

    /** Where the signed-in user is signed in. */
    @GetMapping("/sessions")
    public List<SessionDto> sessions() {
        UserAccount user = authService.currentAccount();
        return sessions.list(user.getId(), CurrentUser.sessionId().orElse(null));
    }

    /** Ends one of the user's sessions (this one included: the browser then signs out). */
    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void endSession(@PathVariable String id) {
        sessions.endOwn(authService.currentAccount(), id);
    }

    /** Signs out everywhere else: every session of the user but this one. */
    @DeleteMapping("/sessions")
    public EndedSessions endOtherSessions() {
        return new EndedSessions(sessions.endOthers(
                authService.currentAccount(), CurrentUser.sessionId().orElse(null)));
    }

    private LoginResponse withCookie(SessionService.Issued issued, ClientInfo client, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.set(issued.refreshToken(), issued.cookieMaxAge(), client));
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return issued.body();
    }
}
