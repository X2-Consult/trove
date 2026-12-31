package org.booklore.service.komga;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.config.security.userdetails.OpdsUserDetails;
import org.booklore.exception.APIException;
import org.booklore.mapper.komga.KomgaMapper;
import org.booklore.model.dto.OpdsUserV2;
import org.booklore.model.dto.komga.KomgaBookDto;
import org.booklore.model.dto.komga.KomgaLibraryDto;
import org.booklore.model.dto.komga.KomgaPageDto;
import org.booklore.model.dto.komga.KomgaPageableDto;
import org.booklore.model.dto.komga.KomgaSeriesDto;
import org.booklore.model.dto.settings.AppSettings;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookFileEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.entity.UserPermissionsEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookRepository;
import org.booklore.repository.LibraryRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.MagicShelfService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.reader.CbxReaderService;
import org.booklore.service.browse.BrowseScope;
import org.booklore.service.browse.BrowseScopeFactory;
import org.booklore.service.restriction.ContentRestrictionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class KomgaServiceTest {

    @Mock
    private BookRepository bookRepository;

    @Mock
    private LibraryRepository libraryRepository;

    @Mock
    private KomgaMapper komgaMapper;
    
    @Mock
    private MagicShelfService magicShelfService;
    
    @Mock
    private CbxReaderService cbxReaderService;
    
    @Mock
    private AppSettingService appSettingService;

    @Mock
    private AuthenticationService authenticationService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private ContentRestrictionService contentRestrictionService;

    @Mock
    private BrowseScopeFactory scopeFactory;

    @Mock
    private KomgaBookIndex bookIndex;

    @InjectMocks
    private KomgaService komgaService;

    private LibraryEntity library;
    private List<BookEntity> seriesBooks;

    @BeforeEach
    void setUp() {
        library = new LibraryEntity();
        library.setId(1L);
        
        // Mock app settings (lenient because not all tests use this)
        AppSettings appSettings = new AppSettings();
        appSettings.setKomgaGroupUnknown(true);
        lenient().when(appSettingService.getAppSettings()).thenReturn(appSettings);

        // Signed in through an OPDS account belonging to an admin unless a test says otherwise.
        signInAs(BookLoreUserEntity.builder().id(100L)
                .permissions(UserPermissionsEntity.builder().permissionAdmin(true).build())
                .libraries(new ArrayList<>()).isDefaultPassword(false).build());
        lenient().when(contentRestrictionService.applyRestrictions(anyList(), any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(scopeFactory.forUser(anyLong(), anyBoolean(), anySet()))
                .thenAnswer(inv -> new BrowseScope(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), null));
        lenient().when(bookIndex.load(anyList())).thenAnswer(inv -> byIds(inv.getArgument(0)));

        // Create multiple books for testing pagination
        seriesBooks = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            BookMetadataEntity metadata = BookMetadataEntity.builder()
                    .title("Book " + i)
                    .seriesName("Test Series")
                    .seriesNumber((float) i)
                    .pageCount(null)  // Test null pageCount
                    .build();

            BookEntity book = new BookEntity();
            book.setId((long) i);
            book.setLibrary(library);
            book.setMetadata(metadata);
            book.setAddedOn(Instant.now());

            BookFileEntity pdf = new BookFileEntity();
            pdf.setId((long) i);
            pdf.setBook(book);
            pdf.setFileSubPath("author/title");
            pdf.setFileName("book-" + i + ".pdf");
            pdf.setBookType(BookFileType.PDF);
            pdf.setBookFormat(true);

            book.setBookFiles(List.of(pdf));

            seriesBooks.add(book);
        }
    }

    @Test
    void shouldReturnAllBooksWhenUnpagedIsTrue() {
        // Given
        when(bookIndex.seriesRows(any(), eq(1L))).thenReturn(rows(seriesBooks.reversed(), "Test Series"));
        
        // Mock the mapper to return DTOs
        for (BookEntity book : seriesBooks) {
            KomgaBookDto dto = KomgaBookDto.builder()
                    .id(book.getId().toString())
                    .name(book.getMetadata().getTitle())
                    .build();
            when(komgaMapper.toKomgaBookDto(book)).thenReturn(dto);
        }

        // When: Request with unpaged=true
        KomgaPageableDto<KomgaBookDto> result = komgaService.getBooksBySeries("1-test-series", 0, 20, true);

        // Then: Should return all 50 books
        assertThat(result).isNotNull();
        assertThat(result.getContent()).hasSize(50);
        assertThat(result.getTotalElements()).isEqualTo(50);
        assertThat(result.getTotalPages()).isEqualTo(1);
        assertThat(result.getSize()).isEqualTo(50);
        assertThat(result.getNumber()).isEqualTo(0);
    }

    @Test
    void shouldReturnPagedBooksWhenUnpagedIsFalse() {
        // Given: the series' books, out of order, with another series' book among them
        List<KomgaBookIndex.SeriesRow> rows = new ArrayList<>(rows(seriesBooks.reversed(), "Test Series"));
        rows.add(new KomgaBookIndex.SeriesRow(999L, 1L, "Other Series", 1f));
        when(bookIndex.seriesRows(any(), eq(1L))).thenReturn(rows);
        
        // Mock the mapper to return DTOs (only for the books that will be used)
        for (int i = 0; i < 20; i++) {
            BookEntity book = seriesBooks.get(i);
            KomgaBookDto dto = KomgaBookDto.builder()
                    .id(book.getId().toString())
                    .name(book.getMetadata().getTitle())
                    .build();
            when(komgaMapper.toKomgaBookDto(book)).thenReturn(dto);
        }

        // When: Request with unpaged=false and page size 20
        KomgaPageableDto<KomgaBookDto> result = komgaService.getBooksBySeries("1-test-series", 0, 20, false);

        // Then: Should return first page with 20 books, in series order, loading only those
        assertThat(result).isNotNull();
        assertThat(result.getContent()).extracting(KomgaBookDto::getId)
                .containsExactlyElementsOf(seriesBooks.subList(0, 20).stream().map(b -> b.getId().toString()).toList());
        verify(bookIndex).load(seriesBooks.subList(0, 20).stream().map(BookEntity::getId).toList());
        assertThat(result.getTotalElements()).isEqualTo(50);
        assertThat(result.getTotalPages()).isEqualTo(3);
        assertThat(result.getSize()).isEqualTo(20);
        assertThat(result.getNumber()).isEqualTo(0);
    }

    @Test
    void shouldHandleNullPageCountInGetBookPages() {
        // Given: Book with null pageCount
        BookMetadataEntity metadata = BookMetadataEntity.builder()
                .title("Test Book")
                .pageCount(null)
                .build();

        BookEntity book = new BookEntity();
        book.setId(100L);
        book.setMetadata(metadata);

        when(bookRepository.findById(100L)).thenReturn(Optional.of(book));

        // When: Get book pages
        List<KomgaPageDto> pages = komgaService.getBookPages(100L);

        // Then: Should return empty list without throwing NPE
        assertThat(pages).isNotNull();
        assertThat(pages).isEmpty();
    }

    @Test
    void shouldReturnCorrectPagesWhenPageCountIsValid() {
        // Given: Book with valid pageCount
        BookMetadataEntity metadata = BookMetadataEntity.builder()
                .title("Test Book")
                .pageCount(5)
                .build();

        BookEntity book = new BookEntity();
        book.setId(100L);
        book.setMetadata(metadata);

        when(bookRepository.findById(100L)).thenReturn(Optional.of(book));

        // When: Get book pages
        List<KomgaPageDto> pages = komgaService.getBookPages(100L);

        // Then: Should return 5 pages
        assertThat(pages).isNotNull();
        assertThat(pages).hasSize(5);
        assertThat(pages.get(0).getNumber()).isEqualTo(1);
        assertThat(pages.get(4).getNumber()).isEqualTo(5);
    }

    @Test
    void anAdminsSeriesInALibraryArePagedByNameLoadingOnlyThePagesBooks() {
        // Names from the database, in its order; each series' books from the library's rows.
        when(komgaMapper.getUnknownSeriesName()).thenReturn("Unknown Series");
        when(bookRepository.findDistinctSeriesNamesGroupedByLibraryId(1L, "Unknown Series"))
                .thenReturn(List.of("Series A", "Series B", "Series C"));
        List<KomgaBookIndex.SeriesRow> rows = new ArrayList<>(rows(seriesBooks.subList(0, 2), "Series A"));
        rows.addAll(rows(seriesBooks.subList(2, 4), "Series B"));
        rows.addAll(rows(seriesBooks.subList(4, 5), "Series C"));
        when(bookIndex.seriesRows(argThat(BrowseScope::isAdmin), eq(1L))).thenReturn(rows);
        when(komgaMapper.toKomgaSeriesDto(anyString(), anyLong(), anyList()))
                .thenAnswer(inv -> KomgaSeriesDto.builder().name(inv.getArgument(0)).booksCount(inv.<List<?>>getArgument(2).size()).build());

        // When: Request first page with size 2
        KomgaPageableDto<KomgaSeriesDto> result = komgaService.getAllSeries(1L, 0, 2, false);

        // Then: Should return only 2 series (not all 3)
        assertThat(result.getContent()).extracting(KomgaSeriesDto::getName).containsExactly("Series A", "Series B");
        assertThat(result.getContent()).extracting(KomgaSeriesDto::getBooksCount).containsExactly(2, 2);
        assertThat(result.getTotalElements()).isEqualTo(3);
        assertThat(result.getTotalPages()).isEqualTo(2);
        assertThat(result.getNumber()).isEqualTo(0);
        assertThat(result.getFirst()).isTrue();
        assertThat(result.getLast()).isFalse();
        // Only the page's books are loaded whole.
        verify(bookIndex).load(List.of(1L, 2L, 3L, 4L));
    }

    private List<BookEntity> byIds(List<Long> ids) {
        return ids.stream().flatMap(id -> seriesBooks.stream().filter(b -> b.getId().equals(id))).toList();
    }

    private static List<KomgaBookIndex.SeriesRow> rows(List<BookEntity> books, String seriesName) {
        return books.stream().map(b -> new KomgaBookIndex.SeriesRow(b.getId(), 1L, seriesName, b.getMetadata().getSeriesNumber())).toList();
    }

    /** The scope of the reader {@link #reader()} signs in: not an admin, library 1 only. */
    private static BrowseScope readerScope() {
        return argThat(scope -> scope != null && !scope.isAdmin() && scope.userId() == 200L && scope.libraryIds().equals(Set.of(1L)));
    }

    @Test
    void readersBooksArePagedFromTheBooksTheyCanSee() {
        reader();
        when(bookIndex.count(readerScope(), isNull())).thenReturn(49L);
        when(bookIndex.idPage(readerScope(), isNull(), eq(20), eq(20)))
                .thenReturn(seriesBooks.subList(20, 40).stream().map(BookEntity::getId).toList());
        when(komgaMapper.toKomgaBookDto(any())).thenAnswer(inv -> KomgaBookDto.builder().id(inv.<BookEntity>getArgument(0).getId().toString()).build());

        KomgaPageableDto<KomgaBookDto> result = komgaService.getAllBooks(null, 1, 20);

        assertThat(result.getTotalElements()).isEqualTo(49);
        assertThat(result.getTotalPages()).isEqualTo(3);
        assertThat(result.getContent()).extracting(KomgaBookDto::getId).first().isEqualTo("21");
        assertThat(result.getContent()).hasSize(20);
        assertThat(result.getFirst()).isFalse();
        assertThat(result.getLast()).isFalse();
    }

    @Test
    void aPagePastTheEndIsEmptyWithoutAQuery() {
        when(bookIndex.count(any(), eq(1L))).thenReturn(5L);

        KomgaPageableDto<KomgaBookDto> result = komgaService.getAllBooks(1L, 3, 20);

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isEqualTo(5);
        verify(bookIndex, never()).idPage(any(), any(), anyInt(), anyInt());
    }

    @Test
    void readersSeriesComeFromTheBooksTheyCanSee() {
        reader();
        List<KomgaBookIndex.SeriesRow> rows = new ArrayList<>(rows(seriesBooks.subList(0, 3), "Test Series"));
        // Names differing only in case are one series, as before.
        rows.addAll(rows(seriesBooks.subList(3, 4), "test series"));
        rows.addAll(rows(seriesBooks.subList(4, 5), "Beta"));
        when(bookIndex.seriesRows(readerScope(), isNull())).thenReturn(rows);
        when(komgaMapper.toKomgaSeriesDto(anyString(), anyLong(), anyList()))
                .thenAnswer(inv -> KomgaSeriesDto.builder().name(inv.getArgument(0)).booksCount(inv.<List<?>>getArgument(2).size()).build());

        KomgaPageableDto<KomgaSeriesDto> result = komgaService.getAllSeries(null, 0, 20, false);

        assertThat(result.getContent()).extracting(KomgaSeriesDto::getName).containsExactly("Beta", "Test Series");
        assertThat(result.getContent()).extracting(KomgaSeriesDto::getBooksCount).containsExactly(1, 4);
        verify(bookRepository, never()).findDistinctSeriesNamesGrouped(anyString());
    }

    @Test
    void anAdminsSeriesAcrossLibrariesTakeTheirBooksFromOneLookUp() {
        when(komgaMapper.getUnknownSeriesName()).thenReturn("Unknown Series");
        when(bookRepository.findDistinctSeriesNamesGrouped("Unknown Series")).thenReturn(List.of("Missing", "Test Series"));
        when(bookIndex.seriesRows(argThat(BrowseScope::isAdmin), isNull())).thenReturn(rows(seriesBooks, "Test Series"));
        when(komgaMapper.toKomgaSeriesDto(anyString(), anyLong(), anyList()))
                .thenAnswer(inv -> KomgaSeriesDto.builder().name(inv.getArgument(0)).booksCount(inv.<List<?>>getArgument(2).size()).build());

        KomgaPageableDto<KomgaSeriesDto> result = komgaService.getAllSeries(null, 0, 20, false);

        // A name with no books (the SQL and the mapper can name a book differently) is left out, as before.
        assertThat(result.getContent()).extracting(KomgaSeriesDto::getName).containsExactly("Test Series");
        assertThat(result.getContent().getFirst().getBooksCount()).isEqualTo(50);
        assertThat(result.getTotalElements()).isEqualTo(2);
        verify(bookIndex).load(anyList());
    }

    @Test
    void anUnpagedSeriesListLoadsItsBooksABatchAtATime() {
        reader();
        List<KomgaBookIndex.SeriesRow> rows = new ArrayList<>();
        int big = KomgaBookIndex.LOAD_BATCH * 3 / 5;
        for (long id = 1; id <= big * 2 + 10; id++) {
            rows.add(new KomgaBookIndex.SeriesRow(id, 1L, id <= big ? "A" : id <= big * 2 ? "B" : "C", null));
        }
        when(bookIndex.seriesRows(readerScope(), isNull())).thenReturn(rows);
        when(bookIndex.load(anyList())).thenAnswer(inv -> inv.<List<Long>>getArgument(0).stream().map(id -> {
            BookEntity book = new BookEntity();
            book.setId(id);
            book.setLibrary(library);
            return book;
        }).toList());
        when(komgaMapper.toKomgaSeriesDto(anyString(), anyLong(), anyList()))
                .thenAnswer(inv -> KomgaSeriesDto.builder().name(inv.getArgument(0)).booksCount(inv.<List<?>>getArgument(2).size()).build());

        KomgaPageableDto<KomgaSeriesDto> result = komgaService.getAllSeries(null, 0, 20, true);

        assertThat(result.getContent()).extracting(KomgaSeriesDto::getBooksCount).containsExactly(big, big, 10);
        // A alone, then B and C: each batch at most LOAD_BATCH books, let go of before the next.
        verify(bookIndex, times(2)).load(anyList());
        verify(bookIndex, times(1)).release();
    }

    private void signInAs(BookLoreUserEntity user) {
        lenient().when(authenticationService.getOpdsUser())
                .thenReturn(new OpdsUserDetails(OpdsUserV2.builder().id(7L).userId(user.getId()).username("reader").build()));
        lenient().when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
    }

    /** A non-admin with access to `library` only. */
    private BookLoreUserEntity reader() {
        BookLoreUserEntity user = BookLoreUserEntity.builder().id(200L)
                .permissions(UserPermissionsEntity.builder().permissionAdmin(false).build())
                .libraries(new ArrayList<>(List.of(library))).isDefaultPassword(false).build();
        signInAs(user);
        return user;
    }

    @Test
    void readersOnlySeeTheirOwnLibraries() {
        reader();
        LibraryEntity other = new LibraryEntity();
        other.setId(2L);
        when(libraryRepository.findAll()).thenReturn(List.of(library, other));
        when(komgaMapper.toKomgaLibraryDto(library)).thenReturn(KomgaLibraryDto.builder().id("1").build());

        assertThat(komgaService.getAllLibraries()).extracting(KomgaLibraryDto::getId).containsExactly("1");
    }

    @Test
    void aRestrictedBookIsNotFoundByItsId() {
        BookLoreUserEntity reader = reader();
        BookEntity restricted = seriesBooks.get(0);
        when(bookRepository.findById(1L)).thenReturn(Optional.of(restricted));
        when(contentRestrictionService.applyRestrictions(anyList(), eq(reader.getId()))).thenReturn(List.of());

        assertThatThrownBy(() -> komgaService.getBookById(1L)).isInstanceOf(APIException.class).hasMessageContaining("not found");
        assertThatThrownBy(() -> komgaService.getBookPages(1L)).isInstanceOf(APIException.class);
    }

}
