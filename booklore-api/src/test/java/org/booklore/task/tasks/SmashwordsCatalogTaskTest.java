package org.booklore.task.tasks;

import org.booklore.model.dto.request.TaskCreateRequest;
import org.booklore.model.dto.settings.AppSettings;
import org.booklore.model.dto.settings.MetadataProviderSettings;
import org.booklore.model.enums.TaskType;
import org.booklore.service.NotificationService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.metadata.smashwords.SmashwordsCatalog;
import org.booklore.task.TaskCancellationManager;
import org.booklore.task.TaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmashwordsCatalogTaskTest {

    private SmashwordsCatalog catalog;
    private AppSettingService appSettingService;
    private SmashwordsCatalogTask task;

    @BeforeEach
    void setUp() throws Exception {
        catalog = mock(SmashwordsCatalog.class);
        appSettingService = mock(AppSettingService.class);
        when(catalog.update(any(), any())).thenReturn(new SmashwordsCatalog.UpdateResult(true, 3, null));
        task = new SmashwordsCatalogTask(catalog, appSettingService, mock(NotificationService.class), mock(TaskCancellationManager.class));
    }

    @Test
    void aScheduledRunSkipsTheDownloadWhileSmashwordsIsOff() throws Exception {
        enabled(false);

        assertThat(task.execute(request(true)).getStatus()).isEqualTo(TaskStatus.COMPLETED);

        verify(catalog, never()).update(any(), any());
        assertThat(task.getMetadata()).contains("Skipped: Smashwords is turned off");
    }

    @Test
    void aScheduledRunDownloadsWhileSmashwordsIsOn() throws Exception {
        enabled(true);

        assertThat(task.execute(request(true)).getStatus()).isEqualTo(TaskStatus.COMPLETED);

        verify(catalog).update(any(), any());
    }

    @Test
    void aRunByHandDownloadsEitherWay() throws Exception {
        enabled(false);

        task.execute(request(false));

        verify(catalog).update(any(), any());
    }

    private static TaskCreateRequest request(boolean byCron) {
        return TaskCreateRequest.builder().taskType(TaskType.UPDATE_SMASHWORDS_CATALOG).triggeredByCron(byCron).build();
    }

    private void enabled(boolean on) {
        MetadataProviderSettings.Smashwords smashwords = new MetadataProviderSettings.Smashwords();
        smashwords.setEnabled(on);
        MetadataProviderSettings providers = new MetadataProviderSettings();
        providers.setSmashwords(smashwords);
        when(appSettingService.getAppSettings()).thenReturn(AppSettings.builder().metadataProviderSettings(providers).build());
    }
}
