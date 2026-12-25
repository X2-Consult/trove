package org.booklore.task.tasks;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.request.TaskCreateRequest;
import org.booklore.model.dto.response.EpubTocItem;
import org.booklore.model.dto.response.TaskCreateResponse;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.model.enums.TaskType;
import org.booklore.model.enums.UserPermission;
import org.booklore.model.websocket.TaskProgressPayload;
import org.booklore.model.websocket.Topic;
import org.booklore.repository.BookMetadataRepository;
import org.booklore.repository.BookRepository;
import org.booklore.service.NotificationService;
import org.booklore.service.metadata.BoxSets;
import org.booklore.service.reader.EpubReaderService;
import org.booklore.task.TaskCancellationManager;
import org.booklore.task.TaskStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Marks undecided books that hold several books as box sets; see {@link BoxSets} and
 * {@link TaskType#FIND_BOX_SETS}. Only files of series books with no number are opened.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FindBoxSetsTask implements Task {

    private static final long MIN_NOTIFICATION_INTERVAL_MS = 500;
    private static final int EXAMPLES = 5;

    private final BookMetadataRepository bookMetadataRepository;
    private final BookRepository bookRepository;
    private final EpubReaderService epubReaderService;
    private final PlatformTransactionManager transactionManager;
    private final NotificationService notificationService;
    private final TaskCancellationManager cancellationManager;

    private long lastNotification;
    private volatile String lastResult;

    record Candidate(String title, String subtitle, String seriesName, Float seriesNumber, List<String> fileNames, boolean hasEpub) {
    }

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
        long start = System.currentTimeMillis();

        List<Object[]> rows = bookMetadataRepository.findUndecidedBoxSetRows();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setReadOnly(true);
        int marked = 0;
        int opened = 0;
        int failed = 0;
        boolean cancelled = false;
        List<String> examples = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (cancellationManager.isTaskCancelled(taskId)) {
                cancelled = true;
                break;
            }
            Long bookId = (Long) rows.get(i)[0];
            progress(taskId, (int) (100L * i / rows.size()), String.format("Checked %d of %d books, found %d box sets", i, rows.size(), marked),
                    TaskStatus.IN_PROGRESS, false);
            try {
                Candidate book = tx.execute(status -> bookRepository.findById(bookId).map(FindBoxSetsTask::candidate).orElse(null));
                if (book == null) {
                    continue;
                }
                String reason = BoxSets.saysSo(book.title(), book.subtitle()) || BoxSets.saysSo(book.fileNames().toArray(String[]::new))
                        ? "its title or file name says so" : null;
                if (reason == null && book.hasEpub() && book.seriesName() != null && !book.seriesName().isBlank() && book.seriesNumber() == null) {
                    opened++;
                    // in a transaction: the reader loads the book's files lazily
                    EpubTocItem toc = tx.execute(status -> epubReaderService.getBookInfo(bookId, BookFileType.EPUB.name()).getToc());
                    reason = BoxSets.contentsReason(toc, book.title(), book.seriesName(), null,
                            bookMetadataRepository.findOtherTitlesInSeries(book.seriesName(), bookId));
                }
                if (reason != null && bookMetadataRepository.markBoxSet(bookId) > 0) {
                    marked++;
                    log.info("{}: \"{}\" (book {}) is a box set: {}", getTaskType(), book.title(), bookId, reason);
                    if (examples.size() < EXAMPLES) {
                        examples.add("\"" + book.title() + "\"");
                    }
                }
            } catch (Exception e) {
                failed++;
                log.warn("{}: Could not check book {}: {}", getTaskType(), bookId, e.getMessage());
            }
        }

        String summary = String.format("Checked %d undecided books (opened %d), marked %d as box sets", rows.size(), opened, marked)
                + (examples.isEmpty() ? "" : ": " + String.join(", ", examples) + (marked > examples.size() ? " and " + (marked - examples.size()) + " more" : ""))
                + (failed > 0 ? String.format("; %d couldn't be read", failed) : "")
                + (cancelled ? ". Cancelled; the next run carries on." : ".");
        log.info("{}: {} ({} ms)", getTaskType(), summary, System.currentTimeMillis() - start);
        lastResult = summary;
        progress(taskId, 100, summary, cancelled ? TaskStatus.CANCELLED : TaskStatus.COMPLETED, true);
        return response.status(cancelled ? TaskStatus.CANCELLED : TaskStatus.COMPLETED).build();
    }

    private static Candidate candidate(BookEntity book) {
        BookMetadataEntity m = book.getMetadata();
        if (m == null) {
            return null;
        }
        List<BookFileEntity> files = book.getBookFiles() == null ? List.of() : book.getBookFiles();
        return new Candidate(m.getTitle(), m.getSubtitle(), m.getSeriesName(), m.getSeriesNumber(),
                files.stream().map(BookFileEntity::getFileName).filter(n -> n != null && !n.isBlank()).toList(),
                files.stream().anyMatch(f -> f.getBookType() == BookFileType.EPUB));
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

    /** The last run's result, until the server restarts. */
    @Override
    public String getMetadata() {
        return lastResult != null ? "Last run: " + lastResult : null;
    }

    @Override
    public TaskType getTaskType() {
        return TaskType.FIND_BOX_SETS;
    }
}
