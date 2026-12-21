package com.datamine.auth.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * What a session records about the client: its browser and its address. The address is the one the proxies in
 * front report ({@code X-Forwarded-For}, read by the server's forwarded-header support).
 *
 * @param secure whether the browser reached DataMine over HTTPS
 */
public record ClientInfo(String userAgent, String address, boolean secure) {

    public static ClientInfo of(HttpServletRequest request) {
        return new ClientInfo(
                clip(request.getHeader("User-Agent"), 400), clip(request.getRemoteAddr(), 64), request.isSecure());
    }

    private static String clip(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String v = value.strip();
        return v.length() <= max ? v : v.substring(0, max);
    }
}
