package org.booklore.service.kobo;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.kobo.KoboResources;
import org.booklore.util.kobo.KoboUrlBuilder;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Slf4j
@Service
@RequiredArgsConstructor
public class KoboInitializationService {

    private final KoboServerProxy koboServerProxy;
    private final KoboResourcesComponent koboResourcesComponent;
    private final KoboUrlBuilder koboUrlBuilder;

    public ResponseEntity<KoboResources> initialize(String token) throws JacksonException {
        JsonNode body = null;
        try {
            var response = koboServerProxy.proxyCurrentRequest(null, false);
            body = response != null ? response.getBody() : null;
        } catch (Exception e) {
            log.warn("Failed to get response from Kobo /v1/initialization, fallback to noproxy", e);
        }

        JsonNode resources = mergeResources(koboResourcesComponent.getResources(),
                body != null ? body.get("Resources") : null);

        if (resources instanceof ObjectNode objectNode) {
            UriComponentsBuilder baseBuilder = koboUrlBuilder.baseBuilder();

            objectNode.put("image_host", baseBuilder.build().toUriString());
            objectNode.put("image_url_template", koboUrlBuilder.imageUrlTemplate(token));
            objectNode.put("image_url_quality_template", koboUrlBuilder.imageUrlQualityTemplate(token));
            objectNode.put("library_sync", koboUrlBuilder.librarySyncUrl(token));
        }

        return ResponseEntity.ok()
                .header("x-kobo-apitoken", "e30=")
                .body(new KoboResources(resources));
    }

    /**
     * Starts from our bundled resource list and lays the Kobo store's values over it. Kobo's
     * values win where both have a key, but a key Kobo leaves out (it has sent a cut-down list
     * before) is still sent from our copy, so the device never loses an endpoint it needs.
     */
    private JsonNode mergeResources(JsonNode local, JsonNode fromKobo) {
        if (!(local instanceof ObjectNode localObject)) {
            return fromKobo != null ? fromKobo : local;
        }
        ObjectNode merged = localObject.deepCopy();
        if (fromKobo instanceof ObjectNode koboObject) {
            koboObject.properties().forEach(entry -> {
                if (!entry.getValue().isNull()) {
                    merged.set(entry.getKey(), entry.getValue());
                }
            });
        }
        return merged;
    }
}
