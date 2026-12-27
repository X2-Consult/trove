package org.booklore.model.dto.kobo;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Kobo sync replies go through the same Jackson setup as the rest of the app. Module discovery used
 * to pick up Blackbird, whose generated getters broke these replies on their boolean fields
 * (GitHub issue #3), so the app now runs on plain Jackson.
 */
class KoboSyncJsonTest {

    private final JsonMapper mapper = JsonMapper.builder().findAndAddModules().build();

    @Test
    void moduleDiscoveryFindsNoGetterGeneratingModule() {
        assertThat(mapper.registeredModules())
                .extracting(JacksonModule::getModuleName)
                .noneMatch(name -> name.contains("Blackbird") || name.contains("Afterburner"));
    }

    @Test
    void newEntitlementUsesKoboFieldNames() throws Exception {
        BookEntitlement entitlement = BookEntitlement.builder()
                .id("42").status("Active").crossRevisionId("42").revisionId("42")
                .activePeriod(BookEntitlement.ActivePeriod.builder().from("2026-01-01T00:00:00Z").build())
                .build();
        NewEntitlement reply = NewEntitlement.builder()
                .newEntitlement(BookEntitlementContainer.builder().bookEntitlement(entitlement).build())
                .build();

        String json = mapper.writeValueAsString(List.of(reply));

        assertThat(json)
                .startsWith("[{\"NewEntitlement\":{\"BookEntitlement\":{")
                .contains("\"ActivePeriod\":{\"From\":\"2026-01-01T00:00:00Z\"}",
                        "\"IsRemoved\":false", "\"IsHiddenFromArchive\":false", "\"IsLocked\":false",
                        "\"Accessibility\":\"Full\"", "\"OriginCategory\":\"Imported\"", "\"Id\":\"42\"");
    }
}
