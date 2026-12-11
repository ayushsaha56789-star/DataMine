package com.datamine.common.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.web.client.RestClient;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends audit events to auth-service in the background, in order. If auth-service is down the event is logged and
 * dropped; the user's action is never slowed down or failed by auditing.
 */
public class RemoteAuditRecorder implements AuditRecorder, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RemoteAuditRecorder.class);

    private final RestClient client;
    private final ThreadPoolExecutor executor;

    public RemoteAuditRecorder(RestClient client) {
        this.client = client;
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(1000),
                runnable -> {
                    Thread thread = new Thread(runnable, "audit-sender");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    @Override
    public void record(AuditEntry entry) {
        executor.execute(() -> send(entry));
    }

    private void send(AuditEntry entry) {
        try {
            client.post().uri("/internal/audit").body(entry).retrieve().toBodilessEntity();
        } catch (RuntimeException ex) {
            log.warn("Audit event {} by {} was not stored: {}", entry.action(), entry.username(), ex.getMessage());
        }
    }

    @Override
    public void destroy() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(5, TimeUnit.SECONDS);
    }
}
