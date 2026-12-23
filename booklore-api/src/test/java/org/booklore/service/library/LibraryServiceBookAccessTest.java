package org.booklore.service.library;

import org.booklore.exception.ApiError;
import org.booklore.mapper.BookMapper;
import org.booklore.model.dto.Book;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.repository.BookRepository;
import org.booklore.repository.LibraryRepository;
import org.booklore.service.restriction.BookAccessService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** The library book endpoints check the library in the controller; content restrictions apply here. */
@ExtendWith(MockitoExtension.class)
class LibraryServiceBookAccessTest {

    @Mock
    private LibraryRepository libraryRepository;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private BookMapper bookMapper;
    @Mock
    private BookAccessService bookAccessService;

    @InjectMocks
    private LibraryService libraryService;

    @Test
    void getBooksLeavesOutRestrictedBooks() {
        BookEntity allowed = BookEntity.builder().id(1L).build();
        BookEntity restricted = BookEntity.builder().id(2L).build();
        Book allowedDto = Book.builder().id(1L).build();
        when(libraryRepository.findById(4L)).thenReturn(Optional.of(LibraryEntity.builder().id(4L).build()));
        when(bookRepository.findAllWithMetadataByLibraryId(4L)).thenReturn(List.of(allowed, restricted));
        when(bookAccessService.filterAccessible(List.of(allowed, restricted))).thenReturn(List.of(allowed));
        when(bookMapper.toBook(allowed)).thenReturn(allowedDto);

        assertThat(libraryService.getBooks(4L)).containsExactly(allowedDto);
        verify(bookMapper, never()).toBook(restricted);
    }

    @Test
    void getBookRefusesARestrictedBook() {
        BookEntity restricted = BookEntity.builder().id(2L).build();
        when(libraryRepository.findById(4L)).thenReturn(Optional.of(LibraryEntity.builder().id(4L).build()));
        when(bookRepository.findBookByIdAndLibraryId(2L, 4L)).thenReturn(Optional.of(restricted));
        doThrow(ApiError.FORBIDDEN.createException("no")).when(bookAccessService).assertAccess(restricted);

        assertThatThrownBy(() -> libraryService.getBook(4L, 2L)).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(bookMapper);
    }
}
