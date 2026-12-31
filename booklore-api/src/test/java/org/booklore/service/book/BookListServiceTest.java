package org.booklore.service.book;

import jakarta.persistence.EntityManager;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.Shelf;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.repository.BookRepository;
import org.booklore.service.progress.ReadingProgressService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookListServiceTest {

    @Mock
    private AuthenticationService authenticationService;
    @Mock
    private BookRepository bookRepository;
    @Mock
    private BookQueryService bookQueryService;
    @Mock
    private ReadingProgressService readingProgressService;
    @Mock
    private BookService bookService;
    @Mock
    private EntityManager entityManager;

    @InjectMocks
    private BookListService bookList;

    private static BookLoreUser user(boolean admin, List<Library> libraries) {
        BookLoreUser.UserPermissions permissions = new BookLoreUser.UserPermissions();
        permissions.setAdmin(admin);
        return BookLoreUser.builder().id(7L).permissions(permissions).assignedLibraries(libraries).isDefaultPassword(false).build();
    }

    private static List<Book> books(List<Long> ids) {
        return ids.stream().map(id -> Book.builder().id(id).shelves(Set.of()).build()).toList();
    }

    @Test
    void anAdminGetsEveryBookInBatchesWithTheirProgressAndNoRestrictions() {
        when(authenticationService.getAuthenticatedUser()).thenReturn(user(true, List.of()));
        when(bookRepository.findListedBookIds()).thenReturn(List.of(1L, 2L, 3L, 4L, 5L));
        when(bookQueryService.bookIdsWithComicMetadata()).thenReturn(Set.of());
        when(bookQueryService.getListBooksByIds(any(), eq(true), eq(null), any()))
                .thenAnswer(call -> books(call.getArgument(0)));
        when(readingProgressService.fetchUserProgress(anyLong(), anySet())).thenReturn(Map.of(1L, new UserBookProgressEntity()));

        List<List<Book>> batches = new ArrayList<>();
        bookList.forEachBatch(true, 2, batches::add);

        assertThat(batches).extracting(batch -> batch.stream().map(Book::getId).toList())
                .containsExactly(List.of(1L, 2L), List.of(3L, 4L), List.of(5L));
        verify(readingProgressService, times(5)).enrichBookWithProgress(any(), any(), any());
        // Each batch is let go of once it's written.
        verify(entityManager, times(3)).clear();
    }

    @Test
    void anyoneElseGetsTheirLibrariesBooksWithTheirRestrictionsAndOwnShelves() {
        Library library = Library.builder().id(3L).build();
        when(authenticationService.getAuthenticatedUser()).thenReturn(user(false, List.of(library)));
        when(bookRepository.findListedBookIdsByLibraryIds(Set.of(3L))).thenReturn(List.of(10L));
        when(bookQueryService.bookIdsWithComicMetadata()).thenReturn(Set.of());
        when(bookQueryService.getListBooksByIds(eq(List.of(10L)), eq(false), eq(7L), any()))
                .thenAnswer(call -> books(call.getArgument(0)));
        Set<Shelf> ownShelves = Set.of(Shelf.builder().id(1L).userId(7L).build());
        when(bookService.filterShelvesByUserId(any(), eq(7L))).thenReturn(ownShelves);

        List<Book> books = bookList.books(false);

        assertThat(books).extracting(Book::getId).containsExactly(10L);
        assertThat(books.getFirst().getShelves()).isEqualTo(ownShelves);
    }

    @Test
    void someoneWithNoLibrariesGetsNothing() {
        when(authenticationService.getAuthenticatedUser()).thenReturn(user(false, List.of()));

        assertThat(bookList.books(false)).isEmpty();
        verifyNoInteractions(bookQueryService, readingProgressService);
    }
}
