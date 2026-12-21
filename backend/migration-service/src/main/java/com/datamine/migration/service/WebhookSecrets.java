package com.datamine.migration.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.crypto.EncryptedValues;
import com.datamine.common.crypto.SecretCipher;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.repository.WebhookRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Keeps webhook addresses and signing secrets on the current encryption key (see {@link EncryptedValues}): at start,
 * and from Settings, System.
 */
@Service
public class WebhookSecrets extends EncryptedValues<Webhook> {

    private final WebhookRepository webhooks;

    public WebhookSecrets(
            WebhookRepository webhooks,
            SecretCipher cipher,
            AuditLogger audit,
            PlatformTransactionManager transactionManager) {
        super(cipher, audit, transactionManager, "webhook", "webhooks", "addresses and signing secrets");
        this.webhooks = webhooks;
    }

    @Override
    protected List<Webhook> all() {
        return webhooks.findAllByOrderByNameAscIdAsc();
    }

    @Override
    protected Optional<Webhook> reload(Webhook webhook) {
        return webhooks.findById(webhook.getId());
    }

    @Override
    protected String name(Webhook webhook) {
        return webhook.getName();
    }

    @Override
    protected List<Sealed> sealed(Webhook w) {
        List<Sealed> sealed = new ArrayList<>(2);
        if (SecretCipher.isEncrypted(w.getUrl())) {
            sealed.add(new Sealed(w.getUrl(), w.getUid() + ":url", moved -> w.setAddress(moved, w.getUrlHint())));
        }
        if (SecretCipher.isEncrypted(w.getSecret())) {
            sealed.add(new Sealed(w.getSecret(), w.getUid() + ":secret", w::setSecret));
        }
        return sealed;
    }
}
