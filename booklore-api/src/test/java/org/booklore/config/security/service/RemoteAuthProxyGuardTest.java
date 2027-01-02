package org.booklore.config.security.service;

import org.booklore.config.AppProperties;
import org.booklore.config.security.PeerAddressValve;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteAuthProxyGuardTest {

    private static RemoteAuthProxyGuard guard(String... trusted) {
        var props = new AppProperties();
        var remote = new AppProperties.RemoteAuth();
        remote.setEnabled(true);
        remote.setTrustedProxies(List.of(trusted));
        props.setRemoteAuth(remote);
        return new RemoteAuthProxyGuard(props);
    }

    @Test
    void acceptsOnlyConfiguredProxies() {
        var guard = guard("172.18.0.5", "10.0.0.0/8", "::1/128");

        assertThat(guard.isTrusted("172.18.0.5")).isTrue();
        assertThat(guard.isTrusted("10.20.30.40")).isTrue();
        assertThat(guard.isTrusted("::1")).isTrue();
        assertThat(guard.isTrusted("172.18.0.6")).isFalse();
        assertThat(guard.isTrusted("203.0.113.9")).isFalse();
        assertThat(guard.isTrusted("2001:db8::1")).isFalse();
    }

    @Test
    void ipv4MappedIpv6AddressesMatchTheirIpv4Range() {
        assertThat(guard("127.0.0.0/8").isTrusted("::ffff:127.0.0.1")).isTrue();
    }

    @Test
    void emptyListTrustsNothing() {
        assertThat(guard().isTrusted("127.0.0.1")).isFalse();
    }

    @Test
    void neverLooksUpHostnames() {
        assertThat(guard("127.0.0.0/8").isTrusted("localhost")).isFalse();
        assertThat(guard("127.0.0.0/8").isTrusted(null)).isFalse();
    }

    @Test
    void invalidEntryFailsStartup() {
        assertThatThrownBy(() -> guard("not-an-address/99")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksTheConnectingAddress_notTheForwardedClient() {
        var guard = guard("172.18.0.5");
        var request = new MockHttpServletRequest();
        // What RemoteIpValve leaves after reading X-Forwarded-For from the proxy:
        request.setRemoteAddr("203.0.113.9");
        request.setAttribute(PeerAddressValve.ATTRIBUTE, "172.18.0.5");
        assertThat(guard.isFromTrustedProxy(request)).isTrue();

        // A client that connected directly, claiming to be forwarded by the proxy:
        var direct = new MockHttpServletRequest();
        direct.setRemoteAddr("172.18.0.5");
        direct.setAttribute(PeerAddressValve.ATTRIBUTE, "203.0.113.9");
        assertThat(guard.isFromTrustedProxy(direct)).isFalse();
    }

    @Test
    void hostnamesAreRefusedAtStartup() {
        assertThatThrownBy(() -> guard("caddy")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hostnames");
        assertThatThrownBy(() -> guard("proxy.local/32")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void linkLocalPeerWithAHyphenatedInterfaceNameMatches() {
        assertThat(guard("fe80::/10").isTrusted("fe80:0:0:0:42:acff:fe11:2%br-5f3c2a")).isTrue();
    }

    @Test
    void eachAddressIsReportedOncePerWindow() {
        var guard = guard("127.0.0.1");
        assertThat(guard.firstRefusalInWindow("203.0.113.9")).isTrue();
        assertThat(guard.firstRefusalInWindow("203.0.113.9")).isFalse();
        assertThat(guard.firstRefusalInWindow("203.0.113.10")).isTrue();
    }
}
