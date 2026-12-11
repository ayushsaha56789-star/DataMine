package com.datamine.auth.web;

import com.datamine.auth.dto.AuthDtos.ChangePasswordRequest;
import com.datamine.auth.dto.AuthDtos.LoginRequest;
import com.datamine.auth.dto.AuthDtos.LoginResponse;
import com.datamine.auth.dto.AuthDtos.ProfileUpdateRequest;
import com.datamine.auth.dto.AuthDtos.UserProfile;
import com.datamine.auth.service.AuthService;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Sign-in (public) and the signed-in user's own profile. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @GetMapping("/me")
    public UserProfile me() {
        return authService.me();
    }

    @PutMapping("/me")
    public UserProfile updateMe(@Valid @RequestBody ProfileUpdateRequest request) {
        return authService.updateMe(request);
    }

    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(request);
    }
}
