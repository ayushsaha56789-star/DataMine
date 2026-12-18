package com.datamine.migration.service;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Decides which addresses a webhook may reach. Only http and https, no user name or password in the address, and
 * every address the host resolves to must be public: loopback, private, link-local (cloud metadata), carrier-grade
 * NAT, unique-local, multicast and reserved ranges are refused, unless the host or the address is in
 * {@code DATAMINE_WEBHOOK_ALLOWED_HOSTS}. Checked when a webhook is saved and again before every attempt.
 */
public class UrlGuard {

    /** Resolves a host name; replaced in tests. */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    /** The address may not be used; the message is for people. A temporary refusal (DNS) may pass later. */
    public static class Refused extends RuntimeException {
        private final boolean temporary;

        public Refused(String message) {
            this(message, false);
        }

        public Refused(String message, boolean temporary) {
            super(message);
            this.temporary = temporary;
        }

        public boolean isTemporary() {
            return temporary;
        }
    }

    private record Range(byte[] network, int prefix) {
        boolean contains(InetAddress address) {
            byte[] bytes = address.getAddress();
            if (bytes.length != network.length) return false;
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (bytes[i] != network[i]) return false;
            }
            int rest = prefix % 8;
            if (rest == 0) return true;
            int mask = 0xFF << (8 - rest) & 0xFF;
            return (bytes[full] & mask) == (network[full] & mask);
        }
    }

    static final int MAX_LENGTH = 2000;

    private final List<String> hosts = new ArrayList<>();
    private final List<String> suffixes = new ArrayList<>();
    private final List<Range> ranges = new ArrayList<>();
    private final Resolver resolver;

    public UrlGuard(List<String> allowed) {
        this(allowed, InetAddress::getAllByName);
    }

    public UrlGuard(List<String> allowed, Resolver resolver) {
        this.resolver = resolver;
        for (String entry : allowed == null ? List.<String>of() : allowed) {
            String e = entry == null ? "" : entry.trim().toLowerCase(Locale.ROOT);
            if (e.isEmpty()) continue;
            if (e.startsWith("*.")) {
                suffixes.add(e.substring(1));
            } else if (e.contains("/")) {
                ranges.add(range(e));
            } else if (isLiteral(e)) {
                ranges.add(range(e + (e.contains(":") ? "/128" : "/32")));
            } else {
                hosts.add(e);
            }
        }
    }

    /** The address as a URI, after every check; throws {@link Refused} with the reason. */
    public URI check(String url) {
        if (url == null || url.isBlank()) throw new Refused("Enter the webhook's address");
        String text = url.trim();
        if (text.length() > MAX_LENGTH) throw new Refused("The address is longer than " + MAX_LENGTH + " characters");
        URI uri;
        try {
            uri = new URI(text);
        } catch (URISyntaxException e) {
            throw new Refused("This is not a valid address: " + e.getReason());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new Refused("Use an address that starts with https:// (or http://)");
        }
        if (uri.getRawUserInfo() != null) {
            throw new Refused("Leave the user name and password out of the address");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new Refused("The address has no host name");
        if (uri.getPort() == 0 || uri.getPort() > 65535) throw new Refused("The address has an invalid port");
        host = host.toLowerCase(Locale.ROOT);
        String bare = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if (allowedHost(bare)) return uri;
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(bare);
        } catch (UnknownHostException e) {
            throw new Refused("The host " + bare + " cannot be found", true);
        }
        if (addresses == null || addresses.length == 0) {
            throw new Refused("The host " + bare + " cannot be found", true);
        }
        for (InetAddress address : addresses) {
            if (ranges.stream().anyMatch(r -> r.contains(address))) continue;
            if (!isPublic(address)) {
                throw new Refused("The address " + bare + " (" + address.getHostAddress() + ") is on a private or"
                        + " local network, which webhooks may not reach. An administrator can allow it with"
                        + " DATAMINE_WEBHOOK_ALLOWED_HOSTS");
            }
        }
        return uri;
    }

    /** What is shown of an address: its scheme and host, and the last four characters (Slack's carry a token). */
    public static String hint(URI uri) {
        String text = uri.toString();
        String start = uri.getScheme() + "://" + uri.getRawAuthority();
        String rest = text.substring(Math.min(text.length(), start.length()));
        if (rest.length() <= 1) return start + rest;
        String tail = rest.length() > 8 ? rest.substring(rest.length() - 4) : "";
        return start + "/…" + tail;
    }

    private boolean allowedHost(String host) {
        return hosts.contains(host) || suffixes.stream().anyMatch(host::endsWith);
    }

    /** Public unicast: none of the special-purpose ranges. */
    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress()
                || a.isLoopbackAddress()
                || a.isLinkLocalAddress()
                || a.isSiteLocalAddress()
                || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            int b2 = b[2] & 0xFF;
            if (b0 == 0) return false; // "this network"
            if (b0 == 100 && (b1 & 0xC0) == 64) return false; // carrier-grade NAT, 100.64.0.0/10
            if (b0 == 192 && b1 == 0 && b2 == 0) return false; // IETF protocol assignments
            if (b0 == 192 && b1 == 0 && b2 == 2) return false; // documentation
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return false; // benchmarking
            if (b0 == 198 && b1 == 51 && b2 == 100) return false; // documentation
            if (b0 == 203 && b1 == 0 && b2 == 113) return false; // documentation
            return b0 < 240; // 240.0.0.0/4 reserved, broadcast
        }
        if (a instanceof Inet6Address v6) {
            int b0 = b[0] & 0xFF;
            if ((b0 & 0xFE) == 0xFC) return false; // unique local, fc00::/7
            if (b0 == 0x20 && (b[1] & 0xFF) == 0x01 && (b[2] & 0xFF) == 0x0D && (b[3] & 0xFF) == 0xB8) return false;
            if (v6.isIPv4CompatibleAddress() || isNat64(b)) {
                try {
                    return isPublic(InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16)));
                } catch (UnknownHostException e) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /** 64:ff9b::/96, IPv4 addresses reached through NAT64. */
    private static boolean isNat64(byte[] b) {
        if ((b[0] & 0xFF) != 0 || (b[1] & 0xFF) != 0x64 || (b[2] & 0xFF) != 0xFF || (b[3] & 0xFF) != 0x9B) return false;
        for (int i = 4; i < 12; i++) {
            if (b[i] != 0) return false;
        }
        return true;
    }

    private static boolean isLiteral(String text) {
        return text.matches("\\d{1,3}(\\.\\d{1,3}){3}") || (text.contains(":") && text.matches("[0-9a-f:.]+"));
    }

    private static Range range(String cidr) {
        String[] parts = cidr.split("/", 2);
        if (!isLiteral(parts[0])) {
            throw new IllegalArgumentException("DATAMINE_WEBHOOK_ALLOWED_HOSTS: " + cidr + " is not an address range");
        }
        try {
            byte[] network = InetAddress.getByName(parts[0]).getAddress();
            int prefix = Integer.parseInt(parts[1]);
            if (prefix < 0 || prefix > network.length * 8) throw new NumberFormatException();
            return new Range(network, prefix);
        } catch (UnknownHostException | NumberFormatException e) {
            throw new IllegalArgumentException("DATAMINE_WEBHOOK_ALLOWED_HOSTS: " + cidr + " is not an address range");
        }
    }
}
