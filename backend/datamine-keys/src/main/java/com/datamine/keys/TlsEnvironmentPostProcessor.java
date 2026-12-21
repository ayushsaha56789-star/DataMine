package com.datamine.keys;

import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Encryption in transit. With {@code DATAMINE_TLS=on} (HTTPS at the edge: the UI's nginx or scripts/serve-ui.mjs)
 * and {@code DATAMINE_INTERNAL_TLS=on} (between DataMine's services) the installation's certificates are made when
 * missing ({@link TlsFolder}); the edge certificate names {@code DATAMINE_TLS_HOSTS}.
 *
 * <p>With {@code DATAMINE_INTERNAL_TLS=on} the service also answers only HTTPS, with the services' certificate (SSL
 * bundle {@value #BUNDLE}), registers its secure port with Eureka, so that the others call it at {@code https://},
 * and trusts the installation's authority when it calls them ({@value #INTERNAL}). The service registry (Eureka)
 * stays plain HTTP: what it carries is the services' addresses, no credentials.
 */
public class TlsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** The SSL bundle with the services' certificate and the authority to trust. */
    public static final String BUNDLE = "datamine";

    /** True when the services talk to each other over TLS. */
    public static final String INTERNAL = "datamine.tls.internal";

    static final String EDGE_VARIABLE = "DATAMINE_TLS";
    static final String INTERNAL_VARIABLE = "DATAMINE_INTERNAL_TLS";
    static final String HOSTS_VARIABLE = "DATAMINE_TLS_HOSTS";
    static final String INTERNAL_HOSTS_VARIABLE = "DATAMINE_INTERNAL_TLS_HOSTS";
    static final String FOLDER_VARIABLE = "DATAMINE_TLS_DIR";

    /** True in the discovery server, which leaves encryption in transit alone. */
    static final String REGISTRY = "datamine.tls.registry";

    static final String DEFAULT_HOSTS = "localhost,127.0.0.1";
    static final String PROPERTY_SOURCE = "datamineTls";

    /** The names the services have in Docker, and this computer's own. */
    static final List<String> SERVICE_HOSTS = List.of(
            "api-gateway",
            "auth-service",
            "connection-service",
            "schema-service",
            "migration-service",
            "localhost",
            "127.0.0.1",
            "::1");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Log log;

    public TlsEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(TlsEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        return SecretsEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // the registry answers HTTP whatever the setting (datamine.tls.registry): the services register over it
        if (environment.getProperty(REGISTRY, Boolean.class, false)) return;
        boolean edge = on(environment, EDGE_VARIABLE);
        boolean internal = on(environment, INTERNAL_VARIABLE);
        if (!edge && !internal) return;

        TlsFolder folder = new TlsFolder(folder(environment), RANDOM);
        List<String> edgeHosts = edge ? hosts(environment, HOSTS_VARIABLE, DEFAULT_HOSTS) : null;
        Set<String> serviceHosts = null;
        String ownHost = null;
        if (internal) {
            ownHost = environment.getProperty(
                    "eureka.instance.hostname", environment.getProperty("DATAMINE_HOST", "localhost"));
            serviceHosts = new LinkedHashSet<>(SERVICE_HOSTS);
            serviceHosts.add(ownHost);
            serviceHosts.addAll(hosts(environment, INTERNAL_HOSTS_VARIABLE, ""));
        }
        List<String> made = folder.ensure(edgeHosts, serviceHosts, Instant.now());
        if (!made.isEmpty()) {
            log.info("Made " + String.join(", ", made) + " in " + folder.folder() + ". Trust "
                    + folder.path(TlsFolder.CA_CERT) + " where DataMine's certificates are checked (a browser, other"
                    + " programs that call DataMine).");
        }
        if (!internal) return;

        Map<String, Object> published = new LinkedHashMap<>();
        String bundle = "spring.ssl.bundle.pem." + BUNDLE + ".";
        published.put(bundle + "keystore.certificate", uri(folder.path(TlsFolder.SERVICE_CERT)));
        published.put(bundle + "keystore.private-key", uri(folder.path(TlsFolder.SERVICE_KEY)));
        published.put(bundle + "truststore.certificate", uri(folder.path(TlsFolder.CA_CERT)));
        published.put("server.ssl.bundle", BUNDLE);
        published.put("eureka.instance.secure-port-enabled", "true");
        published.put("eureka.instance.non-secure-port-enabled", "false");
        published.put("eureka.instance.secure-port", "${server.port}");
        // the API gateway's routes to the services
        published.put("spring.cloud.gateway.server.webflux.httpclient.ssl.ssl-bundle", BUNDLE);
        published.put(INTERNAL, "true");
        // after everything else: a property set in a configuration file or the environment still wins
        environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE, published));
        log.info("TLS between the services: this one answers HTTPS as " + ownHost + ", with "
                + folder.path(TlsFolder.SERVICE_CERT));
    }

    /** {@code on}, {@code true}, {@code yes} or {@code 1}; unset, {@code off}, {@code false}, {@code no} or {@code 0}. */
    static boolean on(ConfigurableEnvironment environment, String variable) {
        String value = environment.getProperty(variable);
        if (value == null || value.isBlank()) return false;
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "on", "true", "yes", "1" -> true;
            case "off", "false", "no", "0" -> false;
            default ->
                throw new SecretException(
                        variable + " is '" + value.trim() + "', which DataMine does not understand.",
                        "Set " + variable + " to on or off.");
        };
    }

    /** The names in a list separated by commas or spaces, each checked; at least one unless the fallback is none. */
    static List<String> hosts(ConfigurableEnvironment environment, String variable, String fallback) {
        String value = environment.getProperty(variable);
        if (value == null || value.isBlank()) value = fallback;
        List<String> hosts = new ArrayList<>();
        for (String name : value.split("[,\\s]+")) {
            if (name.isBlank()) continue;
            try {
                String host = CertificateMaker.host(name);
                if (!hosts.contains(host)) hosts.add(host);
            } catch (IllegalArgumentException e) {
                throw new SecretException(
                        variable + " lists " + e.getMessage() + ".",
                        "List the names and addresses DataMine is reached at, separated by commas (for example"
                                + " datamine.example.com,10.0.0.5).");
            }
        }
        if (hosts.isEmpty() && !fallback.isEmpty()) {
            throw new SecretException(
                    variable + " lists no host.", "List the names and addresses DataMine is reached at.");
        }
        return hosts;
    }

    static Path folder(ConfigurableEnvironment environment) {
        String folder = environment.getProperty(FOLDER_VARIABLE);
        String data = environment.getProperty(SecretsEnvironmentPostProcessor.DATA_DIR_VARIABLE);
        try {
            if (folder != null && !folder.isBlank()) return Path.of(folder.trim());
            return Path.of(
                    data != null && !data.isBlank() ? data.trim() : SecretsEnvironmentPostProcessor.DEFAULT_DATA_DIR,
                    "tls");
        } catch (InvalidPathException e) {
            throw new SecretException(
                    "The certificates' place is not a valid path: " + e.getMessage() + ".",
                    "Correct " + FOLDER_VARIABLE + ".",
                    e);
        }
    }

    private static String uri(Path path) {
        return path.toUri().toString();
    }
}
