package org.booklore.service.metadata.smashwords;

import org.booklore.model.dto.settings.AppSettings;
import org.booklore.model.dto.settings.MetadataProviderSettings;
import org.booklore.model.enums.TaskType;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.task.TaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmashwordsCatalogSchedulerTest {

    private AppSettingService appSettingService;
    private SmashwordsCatalog catalog;
    private TaskService taskService;
    private SmashwordsCatalogScheduler scheduler;

    @BeforeEach
    void setUp() {
        appSettingService = mock(AppSettingService.class);
        catalog = mock(SmashwordsCatalog.class);
        taskService = mock(TaskService.class);
        scheduler = new SmashwordsCatalogScheduler(appSettingService, catalog, taskService);
    }

    @Test
    void doesNothingWhileSmashwordsIsOff() {
        enabled(false);
        when(catalog.isDue(any())).thenReturn(true);

        scheduler.keepCurrent();

        verify(taskService, never()).executeCronTask(any());
    }

    @Test
    void updatesWhenDueAndDoesNotRetryStraightAway() {
        enabled(true);
        when(catalog.isDue(SmashwordsCatalogScheduler.MAX_AGE)).thenReturn(true);

        scheduler.keepCurrent();
        scheduler.keepCurrent(); // the first attempt failed, say: not again for RETRY_AFTER

        verify(taskService, times(1)).executeCronTask(TaskType.UPDATE_SMASHWORDS_CATALOG);
    }

    @Test
    void leavesACurrentCatalogueAlone() {
        enabled(true);
        when(catalog.isDue(SmashwordsCatalogScheduler.MAX_AGE)).thenReturn(false);

        scheduler.keepCurrent();

        verify(taskService, never()).executeCronTask(any());
    }

    @Test
    void doesNotStartASecondUpdate() {
        enabled(true);
        when(catalog.isUpdating()).thenReturn(true);
        when(catalog.isDue(any())).thenReturn(true);

        scheduler.keepCurrent();

        verify(taskService, never()).executeCronTask(any());
    }

    private void enabled(boolean on) {
        MetadataProviderSettings.Smashwords smashwords = new MetadataProviderSettings.Smashwords();
        smashwords.setEnabled(on);
        MetadataProviderSettings providers = new MetadataProviderSettings();
        providers.setSmashwords(smashwords);
        when(appSettingService.getAppSettings()).thenReturn(AppSettings.builder().metadataProviderSettings(providers).build());
    }
}
