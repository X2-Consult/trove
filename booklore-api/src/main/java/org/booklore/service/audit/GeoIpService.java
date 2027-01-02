package org.booklore.service.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class GeoIpService {

    private static final String GEO_API_URL = "http://ip-api.com/json/%s?fields=countryCode";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    // Bounded: audited requests come from any address on the internet (failed logins included), and
    // an unbounded map would grow with every new one.
    private final com.github.benmanes.caffeine.cache.Cache<String, String> cache =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .maximumSize(10_000)
                    .expireAfterWrite(java.time.Duration.ofDays(1))
                    .build();

    public String resolveCountryCode(String ip) {
        if (ip == null || ip.isBlank() || isPrivateOrLocal(ip)) {
            return null;
        }
        String result = cache.getIfPresent(ip);
        if (result == null) {
            result = fetchCountryCode(ip);
            cache.put(ip, result);
        }
        return result.isEmpty() ? null : result;
    }

    private String fetchCountryCode(String ip) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(String.format(GEO_API_URL, ip)))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                JsonNode node = objectMapper.readTree(response.body());
                if (node.has("countryCode") && !node.get("countryCode").asText().isBlank()) {
                    return node.get("countryCode").asText();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.debug("Interrupted while resolving country code for IP: {}", ip);
        } catch (Exception e) {
            log.debug("Failed to resolve country code for IP: {}", ip);
        }
        return "";
    }

    private boolean isPrivateOrLocal(String ip) {
        try {
            InetAddress addr = InetAddress.getByName(ip);
            return addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress();
        } catch (Exception e) {
            return true;
        }
    }
}
