package org.booklore.config.security.service;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.booklore.config.AppProperties;
import org.booklore.config.security.PeerAddressValve;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Decides whether a request may use remote (forward-auth) login: only one that arrived directly from
 * a configured trusted proxy ({@code REMOTE_AUTH_TRUSTED_PROXIES}). The remote-auth headers are
 * plain request headers, so a request from anywhere else could name any user it liked.
 */
@Slf4j
@Service
public class RemoteAuthProxyGuard {

    // A literal IPv4 or IPv6 address. IpAddressMatcher resolves anything else through DNS.
    private static final Pattern LITERAL_IP = Pattern.compile("^[0-9a-fA-F:.]+(%[\\w.]+)?$");

    private final List<IpAddressMatcher> trustedProxies;

    public RemoteAuthProxyGuard(AppProperties appProperties) {
        AppProperties.RemoteAuth remoteAuth = appProperties.getRemoteAuth();
        List<String> configured = remoteAuth != null && remoteAuth.getTrustedProxies() != null
                ? remoteAuth.getTrustedProxies() : List.of();
        // An invalid entry fails startup, rather than silently trusting less (or more) than intended.
        this.trustedProxies = configured.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(IpAddressMatcher::new)
                .toList();
        if (remoteAuth != null && remoteAuth.isEnabled()) {
            if (trustedProxies.isEmpty()) {
                log.warn("Remote auth is enabled but REMOTE_AUTH_TRUSTED_PROXIES is empty: every remote login will be refused.");
            } else {
                log.info("Remote auth accepts headers only from: {}", configured);
            }
        }
    }

    public boolean isFromTrustedProxy(HttpServletRequest request) {
        return isTrusted(PeerAddressValve.peerAddress(request));
    }

    boolean isTrusted(String address) {
        if (address == null || !LITERAL_IP.matcher(address).matches()) {
            return false;
        }
        String withoutZone = address.contains("%") ? address.substring(0, address.indexOf('%')) : address;
        for (IpAddressMatcher matcher : trustedProxies) {
            try {
                if (matcher.matches(withoutZone)) {
                    return true;
                }
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return false;
    }
}
