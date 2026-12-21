package com.datamine.common.crypto;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.crypto.SecretCipher.KeyUse;
import com.datamine.common.crypto.SecretCipher.UnreadableSecretException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Keeps the encrypted values of one kind of item (connections, webhooks) on the current encryption key. At start, and
 * when an administrator asks, every value on an older key, or saved by DataMine 1.0 or 1.1 (which recorded no key),
 * is encrypted again with the current one, one item per transaction. A value no key opens is left as it is: where it
 * is used, DataMine asks for it again.
 *
 * @param <T> the item, an entity
 */
public abstract class EncryptedValues<T> implements ApplicationRunner {

    /** One encrypted value of an item: the stored text, the context it is bound to, and where a new text goes. */
    public record Sealed(String stored, String context, Consumer<String> replace) {}

    private static final Logger log = LoggerFactory.getLogger(EncryptedValues.class);

    protected final SecretCipher cipher;
    private final AuditLogger audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final String item;
    private final String items;
    private final String values;

    /**
     * @param item   one item, for messages ("connection")
     * @param items  several ("connections")
     * @param values what the values are ("saved passwords")
     */
    protected EncryptedValues(
            SecretCipher cipher,
            AuditLogger audit,
            PlatformTransactionManager transactionManager,
            String item,
            String items,
            String values) {
        this.cipher = cipher;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.item = item;
        this.items = items;
        this.values = values;
    }

    /** Every item, in the order their names are listed. */
    protected abstract List<T> all();

    /** The item read again in the current transaction, so that what changes on it is saved. */
    protected abstract Optional<T> reload(T item);

    protected abstract String name(T item);

    /** The item's encrypted values; absent ones are left out. */
    protected abstract List<Sealed> sealed(T item);

    public EncryptionStatus status() {
        return readOnly.execute(s -> {
            EncryptionStatus.Tally tally = new EncryptionStatus.Tally(cipher);
            for (T t : all()) {
                KeyUse worst = KeyUse.CURRENT;
                for (Sealed v : sealed(t)) {
                    worst = EncryptionStatus.worse(worst, cipher.use(v.stored(), v.context()));
                }
                tally.add(name(t), worst);
            }
            return tally.status();
        });
    }

    /** Moves every value that can be read to the current key. */
    public ReEncryption reencrypt() {
        List<T> due = readOnly.execute(s -> all().stream()
                .filter(t -> sealed(t).stream().anyMatch(v -> cipher.needsNewKey(v.stored())))
                .toList());
        long moved = 0;
        for (T t : due) {
            try {
                if (Boolean.TRUE.equals(
                        tx.execute(s -> reload(t).map(this::move).orElse(false)))) moved++;
            } catch (OptimisticLockingFailureException e) {
                // Changed while it was being moved: it moves next time.
            }
        }
        return new ReEncryption(moved, status());
    }

    /** {@link #reencrypt()} asked for by an administrator, in the audit trail. */
    public ReEncryption reencryptNow() {
        ReEncryption result = reencrypt();
        EncryptionStatus status = result.status();
        audit.success(
                "ENCRYPTION_REENCRYPT",
                items,
                count(result.moved()) + " moved to key " + status.keyId()
                        + (status.unreadable() > 0 ? ", " + count(status.unreadable()) + " cannot be read" : ""));
        return result;
    }

    /** At start: moves what it can, and says what cannot be read. A failure here does not stop the service. */
    @Override
    public void run(ApplicationArguments args) {
        try {
            ReEncryption result = reencrypt();
            EncryptionStatus status = result.status();
            if (result.moved() > 0) {
                log.info(
                        "Moved the {} of {} to the current encryption key (key id {})",
                        values,
                        count(result.moved()),
                        status.keyId());
            }
            if (status.unreadable() > 0) {
                log.warn(
                        "The {} of {} cannot be read with this installation's encryption keys (key id {}, {} older):"
                                + " {}. Add the key they were saved with to DATAMINE_ENCRYPTION_OLD_KEYS and restart,"
                                + " or enter them again.",
                        values,
                        count(status.unreadable()),
                        status.keyId(),
                        status.olderKeys(),
                        String.join(", ", status.unreadableNames()));
            }
        } catch (RuntimeException e) {
            log.warn("Could not move the {} of {} to the current encryption key", values, items, e);
        }
    }

    private boolean move(T t) {
        boolean changed = false;
        for (Sealed v : sealed(t)) {
            if (!cipher.needsNewKey(v.stored())) continue;
            try {
                v.replace().accept(cipher.reencrypt(v.stored(), v.context()));
                changed = true;
            } catch (UnreadableSecretException e) {
                // Left as it is: no key here opens it.
            }
        }
        return changed;
    }

    private String count(long n) {
        return n + " " + (n == 1 ? item : items);
    }
}
