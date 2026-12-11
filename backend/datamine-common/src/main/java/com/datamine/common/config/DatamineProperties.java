package com.datamine.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Settings shared by every DataMine servlet service ({@code datamine.*}). The defaults in
 * {@code datamine-common.yml} are for local development only: set {@code DATAMINE_JWT_SECRET} and
 * {@code DATAMINE_INTERNAL_KEY} anywhere else.
 */
@ConfigurationProperties(prefix = "datamine")
public class DatamineProperties {

    /** Values that mark the built-in development secrets, used to warn at startup. */
    public static final String DEV_MARKER = "dev-only";

    private final Security security = new Security();
    private final Audit audit = new Audit();
    private final Connections connections = new Connections();

    public Security getSecurity() {
        return security;
    }

    public Audit getAudit() {
        return audit;
    }

    public Connections getConnections() {
        return connections;
    }

    public static class Security {
        /** HMAC secret used to sign and verify JWTs (at least 32 bytes). */
        private String jwtSecret;

        /** Expected token issuer. */
        private String issuer = "datamine";

        /** Shared key other services send in {@code X-Internal-Key} when calling {@code /internal/**}. */
        private String internalKey;

        /** Extra paths reachable without a token, e.g. {@code /api/auth/login}. */
        private List<String> publicPaths = new ArrayList<>();

        public String getJwtSecret() {
            return jwtSecret;
        }

        public void setJwtSecret(String jwtSecret) {
            this.jwtSecret = jwtSecret;
        }

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public String getInternalKey() {
            return internalKey;
        }

        public void setInternalKey(String internalKey) {
            this.internalKey = internalKey;
        }

        public List<String> getPublicPaths() {
            return publicPaths;
        }

        public void setPublicPaths(List<String> publicPaths) {
            this.publicPaths = publicPaths;
        }
    }

    public static class Audit {
        /** Service id that stores audit events (resolved through Eureka). */
        private String serviceId = "auth-service";

        /** Turn off to stop sending audit events (tests). */
        private boolean enabled = true;

        public String getServiceId() {
            return serviceId;
        }

        public void setServiceId(String serviceId) {
            this.serviceId = serviceId;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /** Where services fetch connection credentials (connection-service's internal endpoint). */
    public static class Connections {
        /** Eureka name of connection-service. */
        private String serviceId = "connection-service";

        /** Fixed address instead of Eureka, e.g. {@code http://localhost:8082}; empty = use Eureka. */
        private String serviceUrl;

        public String getServiceId() {
            return serviceId;
        }

        public void setServiceId(String serviceId) {
            this.serviceId = serviceId;
        }

        public String getServiceUrl() {
            return serviceUrl;
        }

        public void setServiceUrl(String serviceUrl) {
            this.serviceUrl = serviceUrl;
        }
    }
}
