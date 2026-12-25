package org.booklore.task.tasks;

import org.booklore.model.dto.request.TaskCreateRequest;
import org.booklore.model.dto.response.EpubBookInfo;
import org.booklore.model.dto.response.EpubTocItem;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookMetadataRepository;
import org.booklore.repository.BookRepository;
import org.booklore.service.NotificationService;
import org.booklore.service.reader.EpubReaderService;
import org.booklore.task.TaskCancellationManager;
import org.booklore.task.TaskStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FindBoxSetsTaskTest {

    @Mock
    private BookMetadataRepository bookMetadataRepository;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private EpubReaderService epubReaderService;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private NotificationService notificationService;
    @Mock
    private TaskCancellationManager cancellationManager;

    @InjectMocks
    private FindBoxSetsTask task;

    @Test
    void marksByTitleFileNameOrContentsAndOpensOnlyUnnumberedSeriesBooks() {
        when(bookMetadataRepository.findUndecidedBoxSetRows()).thenReturn(rows(1L, 2L, 3L, 4L, 5L));
        when(bookRepository.findById(1L)).thenReturn(Optional.of(book(1L, "His Obsession: Box Set", null, null, "obsession.epub")));
        when(bookRepository.findById(2L)).thenReturn(Optional.of(book(2L, "G.I. Ho", "G.I. Ho", null, "G.I. Ho Books 1-3.epub")));
        when(bookRepository.findById(3L)).thenReturn(Optional.of(book(3L, "Shaolin Sluts: Spanking and Squirting", "Shaolin Sluts", null, "s.epub")));
        when(bookRepository.findById(4L)).thenReturn(Optional.of(book(4L, "Shaolin Sluts: Spanking", "Shaolin Sluts", 1f, "s1.epub")));
        when(bookRepository.findById(5L)).thenReturn(Optional.of(book(5L, "A Novel", null, null, "novel.epub")));
        when(epubReaderService.getBookInfo(3L, "EPUB")).thenReturn(EpubBookInfo.builder().toc(toc("Book 1 - Spanking", "Book 2 - Squirting")).build());
        when(bookMetadataRepository.markBoxSet(anyLong())).thenReturn(1);

        var response = task.execute(TaskCreateRequest.builder().taskId("t").build());

        assertThat(response.getStatus()).isEqualTo(TaskStatus.COMPLETED);
        verify(bookMetadataRepository).markBoxSet(1L);
        verify(bookMetadataRepository).markBoxSet(2L);
        verify(bookMetadataRepository).markBoxSet(3L);
        verify(bookMetadataRepository, never()).markBoxSet(4L);
        verify(bookMetadataRepository, never()).markBoxSet(5L);
        verify(epubReaderService).getBookInfo(3L, "EPUB");
        verifyNoMoreInteractions(epubReaderService);
        assertThat(task.getMetadata()).contains("marked 3 as box sets").contains("opened 1");
    }

    @Test
    void anUnreadableFileIsCountedAndTheRestCarryOn() {
        when(bookMetadataRepository.findUndecidedBoxSetRows()).thenReturn(rows(3L, 1L));
        when(bookRepository.findById(3L)).thenReturn(Optional.of(book(3L, "Shaolin Sluts", "Shaolin Sluts", null, "s.epub")));
        when(bookRepository.findById(1L)).thenReturn(Optional.of(book(1L, "The Omnibus", null, null, "o.epub")));
        when(epubReaderService.getBookInfo(3L, "EPUB")).thenThrow(new RuntimeException("bad zip"));
        when(bookMetadataRepository.markBoxSet(1L)).thenReturn(1);

        task.execute(TaskCreateRequest.builder().taskId("t").build());

        verify(bookMetadataRepository).markBoxSet(1L);
        assertThat(task.getMetadata()).contains("1 couldn't be read");
    }

    @Test
    void stopsWhenCancelled() {
        when(bookMetadataRepository.findUndecidedBoxSetRows()).thenReturn(rows(1L, 2L));
        when(cancellationManager.isTaskCancelled(anyString())).thenReturn(true);

        var response = task.execute(TaskCreateRequest.builder().taskId("t").build());

        assertThat(response.getStatus()).isEqualTo(TaskStatus.CANCELLED);
        verifyNoInteractions(bookRepository);
    }

    private static List<Object[]> rows(Long... ids) {
        List<Object[]> rows = new ArrayList<>();
        for (Long id : ids) {
            rows.add(new Object[]{id, null, null});
        }
        return rows;
    }

    private static BookEntity book(Long id, String title, String series, Float number, String fileName) {
        BookEntity book = new BookEntity();
        book.setId(id);
        book.setMetadata(BookMetadataEntity.builder().bookId(id).title(title).seriesName(series).seriesNumber(number).build());
        BookFileEntity file = new BookFileEntity();
        file.setFileName(fileName);
        file.setBookType(BookFileType.EPUB);
        book.setBookFiles(new ArrayList<>(List.of(file)));
        return book;
    }

    private static EpubTocItem toc(String... labels) {
        return EpubTocItem.builder().children(java.util.Arrays.stream(labels).map(l -> EpubTocItem.builder().label(l).build()).toList()).build();
    }
}
