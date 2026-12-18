package com.datamine.migration.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

/** Which webhook addresses are refused, with a fake DNS (literal addresses never need one). */
class UrlGuardTest {

    private static final Map<String, List<String>> DNS = Map.of(
            "hooks.slack.com", List.of("34.0.0.1"),
            "outlook.office.com", List.of("52.0.0.1", "2603:1000::1"),
            "split.example.com", List.of("34.0.0.2", "10.0.0.7"),
            "metadata.example.com", List.of("169.254.169.254"),
            "inside.example.com", List.of("192.168.1.20"));

    private static UrlGuard guard(String... allowed) {
        return new UrlGuard(List.of(allowed), host -> {
            if (host.matches("[0-9.]+") || host.contains(":")) return new InetAddress[] {InetAddress.getByName(host)};
            List<String> ips = DNS.get(host);
            if (ips == null) throw new UnknownHostException(host);
            InetAddress[] out = new InetAddress[ips.size()];
            for (int i = 0; i < out.length; i++) out[i] = InetAddress.getByName(ips.get(i));
            return out;
        });
    }

    @Test
    void publicAddressesPass() {
        UrlGuard guard = guard();
        assertThat(guard.check("https://hooks.slack.com/services/T0/B0/xyz").getHost())
                .isEqualTo("hooks.slack.com");
        assertThat(guard.check(" https://outlook.office.com/webhook/abc ").toString())
                .isEqualTo("https://outlook.office.com/webhook/abc");
        assertThat(guard.check("http://34.1.2.3:8080/hook").getPort()).isEqualTo(8080);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1",
                "10.1.2.3",
                "172.16.0.1",
                "172.31.255.255",
                "192.168.1.1",
                "169.254.169.254",
                "0.0.0.0",
                "0.1.2.3",
                "100.64.0.1",
                "100.127.255.254",
                "192.0.0.8",
                "192.0.2.1",
                "198.18.0.1",
                "198.19.1.1",
                "198.51.100.7",
                "203.0.113.9",
                "224.0.0.1",
                "240.0.0.1",
                "255.255.255.255",
                "::1",
                "::",
                "fe80::1",
                "fc00::1",
                "fd12:3456::1",
                "ff02::1",
                "2001:db8::1",
                "::ffff:127.0.0.1",
                "::ffff:10.0.0.1",
                "::10.0.0.1",
                "64:ff9b::a00:1",
                "64:ff9b::7f00:1"
            })
    void privateLocalAndSpecialAddressesAreNotPublic(String ip) throws UnknownHostException {
        assertThat(UrlGuard.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "34.0.0.1",
                "8.8.8.8",
                "100.63.0.1",
                "100.128.0.1",
                "172.32.0.1",
                "2603:1000::1",
                "64:ff9b::808:808"
            })
    void publicAddressesArePublic(String ip) throws UnknownHostException {
        assertThat(UrlGuard.isPublic(InetAddress.getByName(ip))).as(ip).isTrue();
    }

    @Test
    void anyPrivateAddressOfAHostRefusesIt() {
        UrlGuard guard = guard();
        assertThatThrownBy(() -> guard.check("https://split.example.com/hook"))
                .isInstanceOf(UrlGuard.Refused.class)
                .hasMessageContaining("split.example.com (10.0.0.7) is on a private or local network")
                .hasMessageContaining("DATAMINE_WEBHOOK_ALLOWED_HOSTS");
        assertThatThrownBy(() -> guard.check("http://metadata.example.com/latest/meta-data/"))
                .hasMessageContaining("169.254.169.254");
        assertThatThrownBy(() -> guard.check("http://169.254.169.254/latest/meta-data/"))
                .hasMessageContaining("private or local network");
        assertThatThrownBy(() -> guard.check("http://[::1]:8080/")).hasMessageContaining("private or local network");
        assertThatThrownBy(() -> guard.check("http://localhost:8080/"))
                .hasMessageContaining("cannot be found"); // the fake DNS knows no localhost
    }

    @Test
    void onlyHttpAndHttpsWithoutUserInfo() {
        UrlGuard guard = guard();
        assertThatThrownBy(() -> guard.check("ftp://hooks.slack.com/x")).hasMessageStartingWith("Use an address that");
        assertThatThrownBy(() -> guard.check("file:///etc/passwd")).hasMessageStartingWith("Use an address that");
        assertThatThrownBy(() -> guard.check("hooks.slack.com/services")).hasMessageStartingWith("Use an address");
        assertThatThrownBy(() -> guard.check("https://user:secret@hooks.slack.com/x"))
                .hasMessage("Leave the user name and password out of the address");
        assertThatThrownBy(() -> guard.check("https://hooks.slack.com:0/x"))
                .hasMessage("The address has an invalid port");
        assertThatThrownBy(() -> guard.check("https:///nohost")).hasMessage("The address has no host name");
        assertThatThrownBy(() -> guard.check("https://hooks.slack.com/a b"))
                .hasMessageStartingWith("This is not a valid");
        assertThatThrownBy(() -> guard.check("  ")).hasMessage("Enter the webhook's address");
        assertThatThrownBy(() -> guard.check("https://hooks.slack.com/" + "x".repeat(2000)))
                .hasMessageContaining("longer than 2000");
    }

    @Test
    void anUnknownHostIsATemporaryRefusal() {
        UrlGuard.Refused unknown = (UrlGuard.Refused)
                org.assertj.core.api.Assertions.catchThrowable(() -> guard().check("https://nowhere.example.com/x"));
        assertThat(unknown.getMessage()).isEqualTo("The host nowhere.example.com cannot be found");
        assertThat(unknown.isTemporary()).isTrue();
        UrlGuard.Refused local = (UrlGuard.Refused)
                org.assertj.core.api.Assertions.catchThrowable(() -> guard().check("http://10.0.0.1/"));
        assertThat(local.isTemporary()).isFalse();
    }

    @Test
    void theAllowListLetsChosenPrivateAddressesThrough() {
        UrlGuard guard = guard(
                " Hooks.Internal ", "*.corp.example", "10.20.0.0/16", "192.168.1.20", "fd00::/8", "", "127.0.0.1");
        assertThat(guard.check("http://hooks.internal/x").getHost()).isEqualTo("hooks.internal"); // not resolved
        assertThat(guard.check("https://ci.build.corp.example/x").getHost()).isEqualTo("ci.build.corp.example");
        assertThat(guard.check("http://10.20.3.4:9000/x").getPort()).isEqualTo(9000);
        assertThat(guard.check("http://inside.example.com/x").getHost()).isEqualTo("inside.example.com");
        assertThat(guard.check("http://[fd00::5]/x").getHost()).isEqualTo("[fd00::5]");
        assertThat(guard.check("http://127.0.0.1:4000/x").getPort()).isEqualTo(4000);
        assertThatThrownBy(() -> guard.check("http://10.21.0.1/x")).hasMessageContaining("private or local");
        assertThatThrownBy(() -> guard.check("http://corp.example/x")).hasMessageContaining("cannot be found");
        assertThatThrownBy(() -> guard.check("http://127.0.0.2/x")).hasMessageContaining("private or local");
    }

    @Test
    void aBadAllowListEntryStopsTheService() {
        assertThatThrownBy(() -> guard("10.0.0.0/33")).hasMessageContaining("10.0.0.0/33 is not an address range");
        assertThatThrownBy(() -> guard("intranet/24")).hasMessageContaining("intranet/24 is not an address range");
    }

    @Test
    void theHintShowsTheHostAndTheLastCharactersOnly() {
        assertThat(UrlGuard.hint(URI.create("https://hooks.slack.com/services/T000/B000/XXXXabcd")))
                .isEqualTo("https://hooks.slack.com/…abcd");
        assertThat(UrlGuard.hint(URI.create("https://example.com:8443/in?token=s3cr3t-9876")))
                .isEqualTo("https://example.com:8443/…9876");
        assertThat(UrlGuard.hint(URI.create("https://example.com/hook"))).isEqualTo("https://example.com/…");
        assertThat(UrlGuard.hint(URI.create("https://example.com/"))).isEqualTo("https://example.com/");
        assertThat(UrlGuard.hint(URI.create("https://example.com"))).isEqualTo("https://example.com");
    }
}
