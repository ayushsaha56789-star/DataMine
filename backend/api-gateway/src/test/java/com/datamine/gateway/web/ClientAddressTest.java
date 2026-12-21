package com.datamine.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.List;

/** Which address a request is from: the rules in ClientAddress. */
class ClientAddressTest {

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "10.1.2.3", "172.18.0.4", "192.168.1.20", "169.254.0.9", "::1", "fd12::3"})
    void aProxyOnThisHostOrAPrivateNetworkIsBelieved(String proxy) throws Exception {
        assertThat(ClientAddress.resolve(peer(proxy), List.of("203.0.113.5"), 1))
                .isEqualTo("203.0.113.5");
    }

    @Test
    void anyOtherSenderIsWhereTheRequestCameFrom() throws Exception {
        assertThat(ClientAddress.resolve(peer("198.51.100.200"), List.of("203.0.113.5"), 1))
                .isEqualTo("198.51.100.200");
    }

    @Test
    void theLastProxyCountsNotWhatTheClientWroteBeforeIt() throws Exception {
        assertThat(ClientAddress.resolve(peer("10.0.0.3"), List.of("198.51.100.1, 203.0.113.5"), 1))
                .isEqualTo("203.0.113.5");
        assertThat(ClientAddress.resolve(peer("10.0.0.3"), List.of("198.51.100.1", "203.0.113.5"), 1))
                .isEqualTo("203.0.113.5");
    }

    @Test
    void moreProxiesCountFurtherFromTheEnd() throws Exception {
        // a load balancer, then nginx: the load balancer wrote the browser's address, nginx the balancer's
        assertThat(ClientAddress.resolve(peer("10.0.0.3"), List.of("198.51.100.1, 203.0.113.5, 10.0.0.9"), 2))
                .isEqualTo("203.0.113.5");
        // fewer than that: past nginx straight away, so the first is what nginx saw
        assertThat(ClientAddress.resolve(peer("10.0.0.3"), List.of("203.0.113.5"), 2))
                .isEqualTo("203.0.113.5");
    }

    @Test
    void withNoProxiesOrNoHeaderTheSenderCounts() throws Exception {
        assertThat(ClientAddress.resolve(peer("127.0.0.1"), List.of("203.0.113.5"), 0))
                .isEqualTo("127.0.0.1");
        assertThat(ClientAddress.resolve(peer("127.0.0.1"), null, 1)).isEqualTo("127.0.0.1");
        assertThat(ClientAddress.resolve(peer("127.0.0.1"), List.of(" , "), 1)).isEqualTo("127.0.0.1");
        assertThat(ClientAddress.resolve(null, List.of("203.0.113.5"), 1)).isEqualTo("unknown");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"unknown", "evil.example", "localhost", "1.2.3", "256.1.1.1", "[2001:db8::1", "fe80::1%eth0"})
    void whatIsNotAnAddressLeavesTheSender(String value) throws Exception {
        assertThat(ClientAddress.resolve(peer("127.0.0.1"), List.of(value), 1)).isEqualTo("127.0.0.1");
    }

    @Test
    void addressesAreReadInTheFormsProxiesWrite() {
        assertThat(ClientAddress.parse("203.0.113.5:4711").getHostAddress()).isEqualTo("203.0.113.5");
        assertThat(ClientAddress.parse("2001:db8::7").getHostAddress()).isEqualTo("2001:db8:0:0:0:0:0:7");
        assertThat(ClientAddress.parse("[2001:db8::7]:443").getHostAddress()).isEqualTo("2001:db8:0:0:0:0:0:7");
        assertThat(ClientAddress.parse("[2001:db8::7]").getHostAddress()).isEqualTo("2001:db8:0:0:0:0:0:7");
        // a name is never looked up: this one would be found
        assertThat(ClientAddress.parse("localhost")).isNull();
    }

    private static InetSocketAddress peer(String literal) throws UnknownHostException {
        return new InetSocketAddress(InetAddress.getByName(literal), 40123);
    }
}
