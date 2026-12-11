package com.datamine.auth.service;

import com.datamine.common.web.ApiException;

/** Minimum password rules: 8 to 128 characters with at least one letter and one digit. */
public final class PasswordPolicy {

    public static final String RULE = "Password must be 8 to 128 characters and contain a letter and a number";

    private PasswordPolicy() {}

    public static void check(String password) {
        if (password == null
                || password.length() < 8
                || password.length() > 128
                || password.chars().noneMatch(Character::isLetter)
                || password.chars().noneMatch(Character::isDigit)) {
            throw ApiException.badRequest(RULE);
        }
    }
}
