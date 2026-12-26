package org.booklore.task.tasks;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.request.TaskCreateRequest;
import org.booklore.model.dto.response.TaskCreateResponse;
import org.booklore.model.dto.settings.MetadataProviderSettings;
import org.booklore.model.enums.TaskType;
import org.booklore.model.enums.UserPermission;
import org.booklore.model.websocket.TaskProgressPayload;
import org.booklore.model.websocket.Topic;
import org.booklore.service.NotificationService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.metadata.smashwords.SmashwordsCatalog;
import org.booklore.task.TaskCancellationManager;
import org.booklore.task.TaskStatus;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CancellationException;

/** Downloads Smashwords' catalogue dump into {@link SmashwordsCatalog}; see {@link TaskType#UPDATE_SMASHWORDS_CATALOG}. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmashwordsCatalogTask implements Task {

    private static final long MIN_NOTIFICATION_INTERVAL_MS = 1000;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH);

    private final SmashwordsCatalog catalog;
    private final AppSettingService appSettingService;
    private final NotificationService notificationService;
    private final TaskCancellationManager cancellationManager;

    private long lastNotification;
    private volatile String lastResult;

    @Override
    public void validatePermissions(BookLoreUser user, TaskCreateRequest request) {
        if (!UserPermission.CAN_ACCESS_TASK_MANAGER.isGranted(user.getPermissions())) {
            throw ApiError.PERMISSION_DENIED.createException(UserPermission.CAN_ACCESS_TASK_MANAGER);
        }
    }

    @Override
    public TaskCreateResponse execute(TaskCreateRequest request) {
        String taskId = request != null && request.getTaskId() != null ? request.getTaskId() : UUID.randomUUID().toString();
        TaskCreateResponse.TaskCreateResponseBuilder response = TaskCreateResponse.builder().taskId(taskId).taskType(getTaskType());
        lastNotification = 0;
        if (request != null && request.isTriggeredByCron() && !smashwordsEnabled()) {
            lastResult = "Skipped: Smashwords is turned off under Metadata Providers";
            log.info("{}: {}", getTaskType(), lastResult);
            progress(taskId, 100, lastResult, TaskStatus.COMPLETED, true);
            return response.status(TaskStatus.COMPLETED).build();
        }
        long start = System.currentTimeMillis();
        try {
            progress(taskId, 0, "Downloading the Smashwords catalogue", TaskStatus.IN_PROGRESS, true);
            SmashwordsCatalog.UpdateResult result = catalog.update(
                    (fraction, books) -> progress(taskId, fraction < 0 ? 50 : (int) Math.min(99, fraction * 100),
                            String.format("Downloaded and indexed %,d books%s", books,
                                    fraction < 0 ? "" : String.format(" (%d%% of the download)", (int) (fraction * 100))),
                            TaskStatus.IN_PROGRESS, false),
                    () -> cancellationManager.isTaskCancelled(taskId));
            String dated = result.sourceDate() != null ? " (Smashwords' catalogue of " + DATE.format(result.sourceDate().atZone(ZoneId.systemDefault())) + ")" : "";
            String summary = result.changed()
                    ? String.format("Indexed %,d Smashwords books%s", result.books(), dated)
                    : String.format("Already up to date: %,d Smashwords books%s", result.books(), dated);
            log.info("{}: {} ({} s)", getTaskType(), summary, (System.currentTimeMillis() - start) / 1000);
            lastResult = summary;
            progress(taskId, 100, summary, TaskStatus.COMPLETED, true);
            return response.status(TaskStatus.COMPLETED).build();
        } catch (CancellationException e) {
            lastResult = "Cancelled; the catalogue already here is still in use";
            progress(taskId, 100, lastResult, TaskStatus.CANCELLED, true);
            return response.status(TaskStatus.CANCELLED).build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failed(taskId, "Interrupted", e);
        } catch (Exception e) {
            throw failed(taskId, e.getMessage(), e);
        }
    }

    private boolean smashwordsEnabled() {
        MetadataProviderSettings settings = appSettingService.getAppSettings().getMetadataProviderSettings();
        return settings != null && settings.getSmashwords() != null && settings.getSmashwords().isEnabled();
    }

    /** Thrown so the task history records the failure, not just the progress message. */
    private IllegalStateException failed(String taskId, String reason, Exception cause) {
        lastResult = "Failed: " + reason + ". The catalogue already here is still in use";
        log.warn("{}: {}", getTaskType(), lastResult);
        progress(taskId, 100, lastResult, TaskStatus.FAILED, true);
        return new IllegalStateException(lastResult, cause);
    }

    private void progress(String taskId, int percent, String message, TaskStatus status, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotification < MIN_NOTIFICATION_INTERVAL_MS) {
            return;
        }
        lastNotification = now;
        try {
            notificationService.sendMessage(Topic.TASK_PROGRESS, TaskProgressPayload.builder()
                    .taskId(taskId).taskType(getTaskType()).message(message).progress(percent).taskStatus(status).build());
        } catch (Exception e) {
            log.debug("Could not send task progress: {}", e.getMessage());
        }
    }

    /** What the catalogue holds, and the last run's result until the server restarts. */
    @Override
    public String getMetadata() {
        String held = catalog.status()
                .map(s -> String.format("%,d books, checked %s", s.books(), format(s.checkedAt())))
                .orElse("Not downloaded yet");
        return lastResult != null ? held + ". Last run: " + lastResult : held;
    }

    private static String format(Instant instant) {
        return instant == null ? "never" : DATE_TIME.format(instant.atZone(ZoneId.systemDefault()));
    }

    @Override
    public TaskType getTaskType() {
        return TaskType.UPDATE_SMASHWORDS_CATALOG;
    }
}
