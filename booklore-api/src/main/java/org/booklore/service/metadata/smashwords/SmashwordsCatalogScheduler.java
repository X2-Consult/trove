package org.booklore.service.metadata.smashwords;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.dto.response.CronConfig;
import org.booklore.model.dto.settings.MetadataProviderSettings;
import org.booklore.model.enums.TaskType;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.task.TaskCronService;
import org.booklore.service.task.TaskService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the Smashwords catalogue current while Smashwords is turned on: downloads it a few minutes
 * after it's turned on, then weekly, unless the task has a schedule of its own, which then keeps it
 * current instead. A failed attempt isn't retried for {@link #RETRY_AFTER}, since each attempt
 * downloads the whole dump.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmashwordsCatalogScheduler {

    static final Duration MAX_AGE = Duration.ofDays(7);
    static final Duration RETRY_AFTER = Duration.ofHours(6);

    private final AppSettingService appSettingService;
    private final SmashwordsCatalog catalog;
    private final TaskService taskService;
    private final TaskCronService taskCronService;

    private volatile Instant lastStarted;

    @Scheduled(initialDelay = 5, fixedDelay = 15, timeUnit = TimeUnit.MINUTES)
    public void keepCurrent() {
        try {
            if (!isEnabled() || catalog.isUpdating() || !catalog.isDue(MAX_AGE)) {
                return;
            }
            if (catalog.isReady() && hasSchedule()) {
                return; // the task's own schedule keeps it current
            }
            Instant now = Instant.now();
            if (lastStarted != null && lastStarted.isAfter(now.minus(RETRY_AFTER))) {
                return;
            }
            lastStarted = now;
            log.info("Smashwords is on and its catalogue is {}; updating it", catalog.isReady() ? "over a week old" : "not downloaded yet");
            taskService.executeCronTask(TaskType.UPDATE_SMASHWORDS_CATALOG);
        } catch (Exception e) {
            log.warn("Could not start the Smashwords catalogue update: {}", e.getMessage());
        }
    }

    private boolean hasSchedule() {
        CronConfig schedule = taskCronService.getCronConfigOrDefault(TaskType.UPDATE_SMASHWORDS_CATALOG);
        return Boolean.TRUE.equals(schedule.getEnabled()) && schedule.getCronExpression() != null && !schedule.getCronExpression().isBlank();
    }

    private boolean isEnabled() {
        MetadataProviderSettings settings = appSettingService.getAppSettings().getMetadataProviderSettings();
        return settings != null && settings.getSmashwords() != null && settings.getSmashwords().isEnabled();
    }
}
