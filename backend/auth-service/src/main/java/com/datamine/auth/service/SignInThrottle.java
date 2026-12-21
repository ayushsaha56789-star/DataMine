package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.SignInFailure;
import com.datamine.auth.repository.SignInFailureRepository;
import com.datamine.common.web.ApiException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sign-in slows down after wrong passwords, for one user name from one address: the first few tries are free, then
 * the next attempt waits 1 second, then twice as long each time, up to {@code datamine.auth.sign-in-wait-max}. The
 * same name from another address, and everyone else, are not affected: an account is never locked for everyone,
 * which anyone who knows a user name could otherwise do again and again. A name no account has counts the same, so
 * the waits do not tell which names exist.
 *
 * <p>An attempt is counted before its password is checked ({@link #begin}), and a right password forgets the count
 * ({@link #succeeded}): attempts sent at the same moment are counted one by one, so they cannot all slip in before
 * the first of them is counted.
 */
@Service
public class SignInThrottle {

    private static final Logger log = LoggerFactory.getLogger(SignInThrottle.class);

    /** Failures that nobody repeated for this long are forgotten. */
    static final Duration FORGET_AFTER = Duration.ofDays(1);

    /** When the address is not known (no request), all such attempts count together. */
    static final String UNKNOWN_ADDRESS = "unknown";

    private final SignInFailureRepository failures;
    private final AuthProperties properties;
    private final Clock clock;
    private final TransactionTemplate ownTransaction;

    public SignInThrottle(
            SignInFailureRepository failures,
            AuthProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.failures = failures;
        this.properties = properties;
        this.clock = clock;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** An attempt, counted: how many in a row from this address so far, and how long the next one must wait. */
    public record Attempt(int inARow, Duration nextWait) {}

    /**
     * Counts an attempt to sign in as this name from this address, before its password is checked, and commits the
     * count at once. Refused with 429 while the name must still wait there; then nothing is counted. Call it outside a
     * transaction: it uses one of its own.
     */
    public Attempt begin(String username, String address, Instant now) {
        String from = addressOf(address);
        try {
            return ownTransaction.execute(status -> count(username, from, now));
        } catch (DataIntegrityViolationException sameMoment) {
            // another attempt made the row at the same moment; it is there now, and locks this one out until counted
            return ownTransaction.execute(status -> count(username, from, now));
        }
    }

    /** The password was right: this name starts again from nothing at this address. */
    @Transactional
    public void succeeded(String username, String address) {
        failures.deleteOne(username, addressOf(address));
    }

    /**
     * Forgets every address's count for this name (an administrator set a new password). Returns at how many of them
     * signing in waited, as the Users page counts them.
     */
    @Transactional
    public int forget(String username) {
        int slowed = slowedAddresses(List.of(username)).getOrDefault(username, 0);
        failures.deleteByUsername(username);
        return slowed;
    }

    /** Per user name, the addresses from which signing in as that name waits after wrong passwords. */
    @Transactional(readOnly = true)
    public Map<String, Integer> slowedAddresses(Collection<String> usernames) {
        Map<String, Integer> counts = new HashMap<>();
        if (usernames.isEmpty()) return counts;
        for (Object[] row : failures.slowedCounts(usernames, Math.max(1, properties.signInFreeTries()))) {
            counts.put((String) row[0], ((Number) row[1]).intValue());
        }
        return counts;
    }

    /** The wait before the next attempt after this many wrong passwords in a row. */
    Duration waitAfter(int inARow) {
        int free = properties.signInFreeTries();
        if (inARow < free) return Duration.ZERO;
        Duration wait = Duration.ofSeconds(1L << Math.min(inARow - free, 30));
        return wait.compareTo(properties.signInWaitMax()) > 0 ? properties.signInWaitMax() : wait;
    }

    @Scheduled(fixedDelayString = "${datamine.auth.session-purge-interval:10m}", initialDelayString = "1m")
    @Transactional
    public void purge() {
        int deleted = failures.deleteLastFailedBefore(clock.instant().minus(FORGET_AFTER));
        if (deleted > 0) log.debug("Forgot the wrong passwords of {} names and addresses after a quiet day", deleted);
    }

    private Attempt count(String username, String address, Instant now) {
        SignInFailure row = failures.findForUpdate(username, address).orElse(null);
        if (row == null) {
            row = new SignInFailure(username, address);
        } else if (row.getNextAttemptAt().isAfter(now)) {
            throw tooSoon(Duration.between(now, row.getNextAttemptAt()));
        }
        Duration wait = waitAfter(row.getFailures() + 1);
        int inARow = row.failed(now, wait);
        failures.saveAndFlush(row);
        return new Attempt(inARow, wait);
    }

    static ApiException tooSoon(Duration wait) {
        return ApiException.tooManyRequests(
                "Too many wrong passwords. Wait " + AuthService.describe(wait) + " before trying again.", wait);
    }

    private static String addressOf(String address) {
        return address == null || address.isBlank() ? UNKNOWN_ADDRESS : address;
    }
}
