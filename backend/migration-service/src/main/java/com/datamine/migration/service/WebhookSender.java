package com.datamine.migration.service;

import com.datamine.migration.config.NotifyProperties;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/** Posts one body to one address and says how it went; never follows redirects, reads at most 1 KB back. */
@Component
public class WebhookSender {

    /** How an attempt went. {@code retryAfter} is the receiver's Retry-After, when it sent one. */
    public record Result(
            boolean ok, Integer status, String error, long tookMs, boolean retryable, Duration retryAfter) {}

    static final String USER_AGENT = "DataMine-Webhook/1.1";
    private static final int READ_LIMIT = 1024;

    private final HttpClient http;
    private final NotifyProperties properties;

    public WebhookSender(HttpClient webhookHttpClient, NotifyProperties properties) {
        this.http = webhookHttpClient;
        this.properties = properties;
    }

    public Result post(URI uri, String body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(properties.webhookTimeout())
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", USER_AGENT)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach(request::header);
        long started = System.nanoTime();
        try {
            HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            String answer = read(response.body());
            long took = (System.nanoTime() - started) / 1_000_000;
            if (status >= 200 && status < 300) return new Result(true, status, null, took, false, null);
            String error = "HTTP " + status + (answer.isBlank() ? "" : ": " + answer.strip());
            if (status >= 300 && status < 400) {
                error = "HTTP " + status + ": the receiver sent the request elsewhere ("
                        + response.headers().firstValue("Location").orElse("no address")
                        + "); DataMine does not follow redirects, so use the final address";
            }
            boolean retryable = status >= 500 || status == 408 || status == 429;
            return new Result(false, status, error, took, retryable, retryAfter(response));
        } catch (HttpConnectTimeoutException e) {
            return failed(started, "Could not connect within " + seconds(properties.webhookConnectTimeout()));
        } catch (HttpTimeoutException e) {
            return failed(started, "No answer within " + seconds(properties.webhookTimeout()));
        } catch (ConnectException e) {
            return failed(
                    started, "Could not connect: " + (e.getMessage() == null ? "connection refused" : e.getMessage()));
        } catch (IOException e) {
            return failed(started, "The request failed: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(started, "Interrupted");
        }
    }

    private static Result failed(long started, String error) {
        return new Result(false, null, error, (System.nanoTime() - started) / 1_000_000, true, null);
    }

    private static String read(InputStream body) {
        try (InputStream in = body) {
            byte[] bytes = in.readNBytes(READ_LIMIT);
            String text = new String(bytes, StandardCharsets.UTF_8).replaceAll("\\s+", " ");
            return text.length() > 300 ? text.substring(0, 300) + "…" : text;
        } catch (IOException e) {
            return "";
        }
    }

    private static Duration retryAfter(HttpResponse<?> response) {
        String value = response.headers().firstValue("Retry-After").orElse(null);
        if (value == null) return null;
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(value.trim())));
        } catch (NumberFormatException notSeconds) {
            try {
                ZonedDateTime at = ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME);
                Duration wait = Duration.between(ZonedDateTime.now(at.getZone()), at);
                return wait.isNegative() ? Duration.ZERO : wait;
            } catch (RuntimeException unreadable) {
                return null;
            }
        }
    }

    private static String seconds(Duration d) {
        return d.toSeconds() + " s";
    }
}
