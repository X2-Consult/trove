package org.booklore.service.kobo;

import org.booklore.model.dto.kobo.KoboResources;
import org.booklore.util.kobo.KoboUrlBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("KoboInitializationService Tests")
class KoboInitializationServiceTest {

    @Mock
    private KoboServerProxy koboServerProxy;

    @Mock
    private KoboResourcesComponent koboResourcesComponent;

    @Mock
    private KoboUrlBuilder koboUrlBuilder;

    @InjectMocks
    private KoboInitializationService service;

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        when(koboUrlBuilder.baseBuilder()).thenReturn(UriComponentsBuilder.fromUriString("http://localhost:8080"));
        when(koboUrlBuilder.imageUrlTemplate("test-token")).thenReturn("http://localhost:8080/kobo/test-token/image/{ImageId}/{Width}/{Height}/false/image.jpg");
        when(koboUrlBuilder.imageUrlQualityTemplate("test-token")).thenReturn("http://localhost:8080/kobo/test-token/image/{ImageId}/{Width}/{Height}/{Quality}/{IsGreyscale}/image.jpg");
        when(koboUrlBuilder.librarySyncUrl("test-token")).thenReturn("http://localhost:8080/kobo/test-token/v1/library/sync");
    }

    @Nested
    @DisplayName("When Kobo proxy returns Resources")
    class WithProxyResources {

        @Test
        @DisplayName("Should use Resources from Kobo proxy response")
        void initialize_usesProxyResources() throws Exception {
            ObjectNode resources = objectMapper.createObjectNode();
            resources.put("library_sync", "https://storeapi.kobo.com/v1/library/sync");
            resources.put("image_host", "https://cdn.kobo.com/book-images/");

            ObjectNode body = objectMapper.createObjectNode();
            body.set("Resources", resources);

            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(body));

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            assertEquals(200, response.getStatusCode().value());
            assertNotNull(response.getBody());
            JsonNode result = response.getBody().getResources();
            assertEquals("http://localhost:8080/kobo/test-token/v1/library/sync", result.get("library_sync").asText());
        }

        @Test
        @DisplayName("Should override image_host with local base URL")
        void initialize_overridesImageHost() throws Exception {
            ObjectNode resources = objectMapper.createObjectNode();
            resources.put("image_host", "https://cdn.kobo.com/book-images/");

            ObjectNode body = objectMapper.createObjectNode();
            body.set("Resources", resources);

            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(body));

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            JsonNode result = response.getBody().getResources();
            assertEquals("http://localhost:8080", result.get("image_host").asText());
        }

        @Test
        @DisplayName("Should override image_url_template with local URL")
        void initialize_overridesImageUrlTemplate() throws Exception {
            ObjectNode resources = objectMapper.createObjectNode();
            resources.put("image_url_template", "https://cdn.kobo.com/book-images/{ImageId}/{Width}/{Height}/false/image.jpg");

            ObjectNode body = objectMapper.createObjectNode();
            body.set("Resources", resources);

            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(body));

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            JsonNode result = response.getBody().getResources();
            assertTrue(result.get("image_url_template").asText().contains("localhost:8080"));
        }
    }

    @Nested
    @DisplayName("Merging local and Kobo Resources")
    class MergeResources {

        @Test
        @DisplayName("Should keep local endpoints that Kobo's response leaves out")
        void initialize_fillsKeysMissingFromKobo() throws Exception {
            ObjectNode local = objectMapper.createObjectNode();
            local.put("library_metadata", "https://storeapi.kobo.com/v1/library/{Ids}/metadata");
            local.put("reading_state", "https://storeapi.kobo.com/v1/library/{Ids}/state");
            local.put("library_book", "https://storeapi.kobo.com/v1/user/library/books/{LibraryItemId}");
            local.put("api_endpoint", "https://storeapi.kobo.com");
            when(koboResourcesComponent.getResources()).thenReturn(local);

            ObjectNode kobo = objectMapper.createObjectNode();
            kobo.put("api_endpoint", "https://storeapi2.kobo.com");
            kobo.putNull("reading_state");
            kobo.put("new_v6_key", "https://storeapi.kobo.com/v1/new");
            ObjectNode body = objectMapper.createObjectNode();
            body.set("Resources", kobo);
            when(koboServerProxy.proxyCurrentRequest(null, false)).thenReturn(ResponseEntity.ok(body));

            JsonNode result = service.initialize("test-token").getBody().getResources();

            assertEquals("https://storeapi2.kobo.com", result.get("api_endpoint").asText());
            assertEquals("https://storeapi.kobo.com/v1/library/{Ids}/state", result.get("reading_state").asText());
            assertEquals("https://storeapi.kobo.com/v1/library/{Ids}/metadata", result.get("library_metadata").asText());
            assertEquals("https://storeapi.kobo.com/v1/user/library/books/{LibraryItemId}", result.get("library_book").asText());
            assertEquals("https://storeapi.kobo.com/v1/new", result.get("new_v6_key").asText());
            assertEquals("http://localhost:8080/kobo/test-token/v1/library/sync", result.get("library_sync").asText());
            assertFalse(local.has("new_v6_key"), "bundled resources must not be mutated");
        }
    }

    @Nested
    @DisplayName("When Kobo proxy fails or returns no Resources")
    class WithoutProxyResources {

        @Test
        @DisplayName("Should fall back to local resources when proxy returns null body")
        void initialize_fallsBackOnNullBody() throws Exception {
            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(null));

            ObjectNode fallbackResources = objectMapper.createObjectNode();
            fallbackResources.put("library_sync", "https://storeapi.kobo.com/v1/library/sync");
            when(koboResourcesComponent.getResources()).thenReturn(fallbackResources);

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            assertEquals(200, response.getStatusCode().value());
            verify(koboResourcesComponent).getResources();
        }

        @Test
        @DisplayName("Should fall back to local resources when proxy throws exception")
        void initialize_fallsBackOnProxyException() throws Exception {
            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenThrow(new RuntimeException("Connection refused"));

            ObjectNode fallbackResources = objectMapper.createObjectNode();
            fallbackResources.put("library_sync", "https://storeapi.kobo.com/v1/library/sync");
            when(koboResourcesComponent.getResources()).thenReturn(fallbackResources);

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            assertEquals(200, response.getStatusCode().value());
            verify(koboResourcesComponent).getResources();
        }

        @Test
        @DisplayName("Should fall back when proxy response has no Resources key")
        void initialize_fallsBackOnMissingResourcesKey() throws Exception {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("SomeOtherKey", "value");

            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(body));

            ObjectNode fallbackResources = objectMapper.createObjectNode();
            fallbackResources.put("library_sync", "https://storeapi.kobo.com/v1/library/sync");
            when(koboResourcesComponent.getResources()).thenReturn(fallbackResources);

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            verify(koboResourcesComponent).getResources();
            assertEquals("http://localhost:8080/kobo/test-token/v1/library/sync",
                    response.getBody().getResources().get("library_sync").asText());
        }

        @Test
        @DisplayName("Should fall back when proxy returns null response")
        void initialize_fallsBackOnNullResponse() throws Exception {
            when(koboServerProxy.proxyCurrentRequest(null, false)).thenReturn(null);

            ObjectNode fallbackResources = objectMapper.createObjectNode();
            fallbackResources.put("library_sync", "https://storeapi.kobo.com/v1/library/sync");
            when(koboResourcesComponent.getResources()).thenReturn(fallbackResources);

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            assertEquals(200, response.getStatusCode().value());
            verify(koboResourcesComponent).getResources();
        }
    }

    @Nested
    @DisplayName("Response Headers")
    class ResponseHeaders {

        @Test
        @DisplayName("Should include x-kobo-apitoken header")
        void initialize_includesApiTokenHeader() throws Exception {
            ObjectNode resources = objectMapper.createObjectNode();
            ObjectNode body = objectMapper.createObjectNode();
            body.set("Resources", resources);

            when(koboServerProxy.proxyCurrentRequest(null, false))
                    .thenReturn(ResponseEntity.ok(body));

            ResponseEntity<KoboResources> response = service.initialize("test-token");

            assertEquals("e30=", response.getHeaders().getFirst("x-kobo-apitoken"));
        }
    }
}
