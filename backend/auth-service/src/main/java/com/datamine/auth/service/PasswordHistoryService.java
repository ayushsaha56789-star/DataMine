package com.datamine.auth.service;

import com.datamine.auth.domain.PasswordHistory;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.repository.PasswordHistoryRepository;
import com.datamine.common.web.ApiException;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A user's passwords before the current one: the current one and the last few before it cannot be chosen again. */
@Service
public class PasswordHistoryService {

    /** Passwords kept besides the current one. */
    static final int KEPT = 4;

    private final PasswordHistoryRepository history;
    private final PasswordEncoder passwordEncoder;

    public PasswordHistoryService(PasswordHistoryRepository history, PasswordEncoder passwordEncoder) {
        this.history = history;
        this.passwordEncoder = passwordEncoder;
    }

    /** Refuses a password that is the user's current one or one of the last before it. */
    @Transactional(readOnly = true)
    public void refuseRecent(UserAccount user, String newPassword) {
        boolean used = passwordEncoder.matches(newPassword, user.getPasswordHash())
                || latest(user).stream().anyMatch(h -> passwordEncoder.matches(newPassword, h.getPasswordHash()));
        if (used) {
            throw ApiException.invalid(Map.of(
                    "newPassword",
                    "You have used this password recently. Choose one that is not among your last " + (KEPT + 1)
                            + "."));
        }
    }

    /** Keeps the user's current password before it is replaced, and forgets those older than the last few. */
    @Transactional
    public void keepCurrent(UserAccount user, Instant now) {
        history.save(new PasswordHistory(user.getId(), user.getPasswordHash(), now));
        List<PasswordHistory> all = history.findByUserIdOrderByChangedAtDescIdDesc(user.getId());
        if (all.size() > KEPT) history.deleteAll(all.subList(KEPT, all.size()));
    }

    private List<PasswordHistory> latest(UserAccount user) {
        List<PasswordHistory> all = history.findByUserIdOrderByChangedAtDescIdDesc(user.getId());
        return all.size() > KEPT ? all.subList(0, KEPT) : all;
    }
}
