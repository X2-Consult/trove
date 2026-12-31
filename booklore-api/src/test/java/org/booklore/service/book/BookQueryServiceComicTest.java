package org.booklore.service.book;

import org.booklore.mapper.ComicMetadataMapper;
import org.booklore.mapper.v2.BookMapperV2;
import org.booklore.model.dto.Book;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.ComicMetadataEntity;
import org.booklore.repository.BookRepository;
import org.booklore.repository.ComicMetadataRepository;
import org.booklore.service.restriction.ContentRestrictionService;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/**
 * The book list adds comic metadata from one lookup on the comic metadata table, never by reading it
 * through each book, which ran one query per book.
 */
class BookQueryServiceComicTest {

    private final BookRepository bookRepository = mock(BookRepository.class);
    private final ComicMetadataRepository comicRepository = mock(ComicMetadataRepository.class);
    private final BookQueryService service = new BookQueryService(
            bookRepository,
            Mappers.getMapper(BookMapperV2.class),
            mock(ContentRestrictionService.class),
            comicRepository,
            Mappers.getMapper(ComicMetadataMapper.class));

    @Test
    void libraryWithoutComicsAsksTheComicTableOnceAndLoadsNothing() {
        // Spied metadata, to check the mapper never reads comic metadata through the book.
        List<BookEntity> books = books(true, 1, 2, 3);
        when(bookRepository.findAllForListByIds(any())).thenReturn(books);
        when(comicRepository.findAllBookIds()).thenReturn(List.of());

        List<Book> result = list(books, false);

        assertThat(result).hasSize(3).allSatisfy(b -> assertThat(b.getMetadata().getComicMetadata()).isNull());
        verify(comicRepository).findAllBookIds();
        verify(comicRepository, never()).findAllByBookIds(anyList());
        books.forEach(b -> verify(b.getMetadata(), never()).getComicMetadata());
    }

    @Test
    void loadsComicMetadataForOnlyTheListedBooksThatHaveIt() {
        List<BookEntity> books = books(false, 1, 2, 3);
        when(bookRepository.findAllForListByIds(any())).thenReturn(books);
        // Book 9 has comic metadata but isn't in this list (another library, say).
        when(comicRepository.findAllBookIds()).thenReturn(List.of(2L, 9L));
        when(comicRepository.findAllByBookIds(List.of(2L))).thenReturn(List.of(comic(2L, "Volume Two")));

        List<Book> result = list(books, true);

        assertThat(result.get(0).getMetadata().getComicMetadata()).isNull();
        assertThat(result.get(1).getMetadata().getComicMetadata().getVolumeName()).isEqualTo("Volume Two");
        assertThat(result.get(2).getMetadata().getComicMetadata()).isNull();
        verify(comicRepository).findAllBookIds();
        verify(comicRepository).findAllByBookIds(List.of(2L));
        verifyNoMoreInteractions(comicRepository);
    }

    @Test
    void loadsManyComicsInBatches() {
        int count = BookQueryService.COMIC_LOOKUP_BATCH * 2 + 5;
        // Plain entities: spies would record every getter call on thousands of books.
        List<BookEntity> books = books(false, LongStream.rangeClosed(1, count).toArray());
        when(bookRepository.findAllForListByIds(any())).thenReturn(books);
        when(comicRepository.findAllBookIds()).thenReturn(LongStream.rangeClosed(1, count).boxed().toList());
        when(comicRepository.findAllByBookIds(anyList())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            return ids.stream().map(id -> comic(id, "V" + id)).toList();
        });

        List<Book> result = list(books, true);

        verify(comicRepository, times(3)).findAllByBookIds(anyList());
        assertThat(result).allSatisfy(b ->
                assertThat(b.getMetadata().getComicMetadata().getVolumeName()).isEqualTo("V" + b.getId()));
    }

    /** The list's books, as the book list endpoint asks for them: one batch, for an admin. */
    private List<Book> list(List<BookEntity> books, boolean includeDescription) {
        List<Long> ids = books.stream().map(BookEntity::getId).toList();
        return service.getListBooksByIds(ids, includeDescription, null, service.bookIdsWithComicMetadata());
    }

    private static List<BookEntity> books(boolean spyMetadata, long... ids) {
        List<BookEntity> books = new ArrayList<>();
        for (long id : ids) {
            BookMetadataEntity metadata = BookMetadataEntity.builder().bookId(id).title("Book " + id).build();
            if (spyMetadata) {
                metadata = spy(metadata);
            }
            BookEntity book = new BookEntity();
            book.setId(id);
            book.setMetadata(metadata);
            books.add(book);
        }
        return books;
    }

    private static ComicMetadataEntity comic(long bookId, String volumeName) {
        return ComicMetadataEntity.builder().bookId(bookId).volumeName(volumeName).build();
    }
}
