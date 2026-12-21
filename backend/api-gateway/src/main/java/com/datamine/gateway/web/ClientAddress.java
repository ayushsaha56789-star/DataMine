package com.datamine.gateway.web;

import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Decides once per request which address the browser has, for the limits here and for the services. A request from
 * a proxy on this host or on a private network (the UI's nginx, scripts/serve-ui.mjs, a load balancer) is from the
 * address those proxies put in X-Forwarded-For, {@code hops} values from the end; any other request is from where it
 * came. The services get that address as the only X-Forwarded-For value: whatever else the header said is dropped,
 * so a client that reaches the gateway directly cannot choose its address by sending the header itself.
 */
public class ClientAddress implements WebFilter, Ordered {

    /** The exchange attribute with the address. */
    public static final String ATTRIBUTE = ClientAddress.class.getName() + ".address";

    static final String FORWARDED_FOR = "X-Forwarded-For";
    static final String UNKNOWN = "unknown";

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");

    private final int hops;

    public ClientAddress(int hops) {
        this.hops = hops;
    }

    /** Before everything else, security included. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String client = resolve(request.getRemoteAddress(), request.getHeaders().get(FORWARDED_FOR), hops);
        exchange.getAttributes().put(ATTRIBUTE, client);
        ServerHttpRequest forwarded = request.mutate()
                .headers(headers -> headers.set(FORWARDED_FOR, client))
                .build();
        return chain.filter(exchange.mutate().request(forwarded).build());
    }

    /** The browser's address as decided for this request. */
    public static String of(ServerWebExchange exchange) {
        String address = exchange.getAttribute(ATTRIBUTE);
        return address != null ? address : UNKNOWN;
    }

    /**
     * The client's address: from X-Forwarded-For when the request came from a proxy that may be believed (loopback
     * or a private network) and {@code hops} is above 0, else where the request came from.
     */
    static String resolve(InetSocketAddress peer, List<String> forwardedFor, int hops) {
        InetAddress from = peer == null ? null : peer.getAddress();
        if (from == null) return peer == null ? UNKNOWN : peer.getHostString();
        String direct = from.getHostAddress();
        if (hops <= 0 || !mayForward(from)) return direct;
        List<String> values = values(forwardedFor);
        if (values.isEmpty()) return direct;
        InetAddress client = parse(values.get(Math.max(0, values.size() - hops)));
        return client == null ? direct : client.getHostAddress();
    }

    /** Proxies DataMine believes: on this host or on a private network. */
    static boolean mayForward(InetAddress address) {
        return address.isLoopbackAddress()
                || address.isSiteLocalAddress()
                || address.isLinkLocalAddress()
                // IPv6 unique local addresses, fc00::/7
                || (address instanceof Inet6Address && (address.getAddress()[0] & 0xFE) == 0xFC);
    }

    private static List<String> values(List<String> headers) {
        List<String> values = new ArrayList<>();
        if (headers == null) return values;
        for (String header : headers) {
            for (String value : header.split(",")) {
                if (!value.isBlank()) values.add(value.strip());
            }
        }
        return values;
    }

    /**
     * An address as proxies write it ({@code 203.0.113.7}, {@code 203.0.113.7:4711}, {@code 2001:db8::7} or
     * {@code [2001:db8::7]:4711}); null for anything else, such as a name or "unknown". Names are never looked up.
     */
    static InetAddress parse(String value) {
        if (value == null || value.length() > 64) return null;
        String literal = value;
        if (literal.startsWith("[")) {
            int end = literal.indexOf(']');
            if (end < 0) return null;
            String rest = literal.substring(end + 1);
            if (!rest.isEmpty() && !rest.matches(":\\d{1,5}")) return null;
            literal = literal.substring(1, end);
        } else if (literal.indexOf(':') == literal.lastIndexOf(':') && literal.contains(".")) {
            int colon = literal.indexOf(':');
            if (colon >= 0) {
                if (!literal.substring(colon + 1).matches("\\d{1,5}")) return null;
                literal = literal.substring(0, colon);
            }
        }
        if (IPV4.matcher(literal).matches()) {
            for (String part : literal.split("\\.")) {
                if (Integer.parseInt(part) > 255) return null;
            }
        } else if (!IPV6.matcher(literal).matches()) {
            return null;
        }
        try {
            // a literal only (digits, dots and colons): InetAddress checks it and looks nothing up
            return InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
