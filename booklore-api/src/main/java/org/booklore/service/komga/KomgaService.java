package org.booklore.service.komga;

import org.booklore.config.security.service.AuthenticationService;
import org.booklore.config.security.userdetails.OpdsUserDetails;
import org.booklore.exception.ApiError;
import org.booklore.mapper.komga.KomgaMapper;
import org.booklore.model.dto.MagicShelf;
import org.booklore.model.dto.komga.*;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.BookMetadataEntity;
import org.booklore.model.entity.LibraryEntity;
import org.booklore.model.enums.BookFileType;
import org.booklore.repository.BookRepository;
import org.booklore.repository.LibraryRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.MagicShelfService;
import org.booklore.service.appsettings.AppSettingService;
import org.booklore.service.browse.BrowseScope;
import org.booklore.service.browse.BrowseScopeFactory;
import org.booklore.service.reader.CbxReaderService;
import org.booklore.service.reader.PdfReaderService;
import org.booklore.service.restriction.ContentRestrictionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class KomgaService {

    private static final Pattern NON_ALPHANUMERIC_PATTERN = Pattern.compile("[^a-z0-9]+");
    private final BookRepository bookRepository;
    private final LibraryRepository libraryRepository;
    private final KomgaMapper komgaMapper;
    private final MagicShelfService magicShelfService;
    private final CbxReaderService cbxReaderService;
    private final PdfReaderService pdfReaderService;
    private final AppSettingService appSettingService;
    private final AuthenticationService authenticationService;
    private final UserRepository userRepository;
    private final ContentRestrictionService contentRestrictionService;
    private final BrowseScopeFactory scopeFactory;
    private final KomgaBookIndex bookIndex;

    /**
     * The Trove user behind the OPDS account making the request. Komga clients sign in with OPDS
     * accounts, each belonging to a Trove user, and see what that user would in the app: their
     * libraries, less anything their content restrictions hide. Admins see everything. The scope
     * says the same for database queries ({@link KomgaBookIndex}).
     */
    private record Viewer(Long userId, boolean admin, Set<Long> libraryIds, BrowseScope scope) {
        boolean canSeeLibrary(Long libraryId) {
            return admin || libraryIds.contains(libraryId);
        }
    }

    private Viewer viewer() {
        OpdsUserDetails details = authenticationService.getOpdsUser();
        Long userId = details.getOpdsUserV2() != null ? details.getOpdsUserV2().getUserId() : null;
        if (userId == null) {
            throw ApiError.FORBIDDEN.createException("Authentication required");
        }
        BookLoreUserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));
        boolean admin = user.getPermissions() != null && user.getPermissions().isPermissionAdmin();
        Set<Long> libraryIds = user.getLibraries() == null ? Set.of()
                : user.getLibraries().stream().map(LibraryEntity::getId).collect(Collectors.toSet());
        return new Viewer(userId, admin, libraryIds, scopeFactory.forUser(userId, admin, libraryIds));
    }

    private List<BookEntity> visible(Viewer viewer, List<BookEntity> books) {
        if (viewer.admin()) {
            return books;
        }
        List<BookEntity> inLibraries = books.stream()
                .filter(book -> book.getLibrary() != null && viewer.canSeeLibrary(book.getLibrary().getId()))
                .collect(Collectors.toList());
        return contentRestrictionService.applyRestrictions(inLibraries, viewer.userId());
    }

    private BookEntity visibleBook(Long bookId) {
        // A book the user can't see is reported exactly like one that doesn't exist.
        return bookRepository.findById(bookId)
                .filter(book -> !visible(viewer(), List.of(book)).isEmpty())
                .orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId));
    }

    public List<KomgaLibraryDto> getAllLibraries() {
        Viewer viewer = viewer();
        return libraryRepository.findAll().stream()
                .filter(library -> viewer.canSeeLibrary(library.getId()))
                .map(komgaMapper::toKomgaLibraryDto)
                .collect(Collectors.toList());
    }

    public KomgaLibraryDto getLibraryById(Long libraryId) {
        LibraryEntity library = libraryRepository.findById(libraryId)
                .filter(found -> viewer().canSeeLibrary(found.getId()))
                .orElseThrow(() -> ApiError.LIBRARY_NOT_FOUND.createException(libraryId));
        return komgaMapper.toKomgaLibraryDto(library);
    }

    public KomgaPageableDto<KomgaSeriesDto> getAllSeries(Long libraryId, int page, int size, boolean unpaged) {
        log.debug("Getting all series for libraryId: {}, page: {}, size: {}", libraryId, page, size);
        
        Viewer viewer = viewer();
        // Check if we should group unknown series
        boolean groupUnknown = appSettingService.getAppSettings().isKomgaGroupUnknown();
        
        // Get distinct series names directly from database (MUCH faster than loading all books).
        // That only works for admins: anyone else's series come from the books they can see.
        List<String> sortedSeriesNames;
        // Each series' book IDs, from the books the user can see. Never the books' whole records: at
        // 60,000 books those took gigabytes.
        Map<String, List<Long>> seriesBookIds = null;
        if (!viewer.admin()) {
            seriesBookIds = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (KomgaBookIndex.SeriesRow row : bookIndex.seriesRows(viewer.scope(), libraryId)) {
                seriesBookIds.computeIfAbsent(row.seriesName(), k -> new ArrayList<>()).add(row.id());
            }
            sortedSeriesNames = new ArrayList<>(seriesBookIds.keySet());
        } else if (groupUnknown) {
            // Use optimized query that groups books without series as "Unknown Series"
            if (libraryId != null) {
                sortedSeriesNames = bookRepository.findDistinctSeriesNamesGroupedByLibraryId(
                    libraryId, komgaMapper.getUnknownSeriesName());
            } else {
                sortedSeriesNames = bookRepository.findDistinctSeriesNamesGrouped(
                    komgaMapper.getUnknownSeriesName());
            }
        } else {
            // Use query that gives each book without series its own entry
            if (libraryId != null) {
                sortedSeriesNames = bookRepository.findDistinctSeriesNamesUngroupedByLibraryId(libraryId);
            } else {
                sortedSeriesNames = bookRepository.findDistinctSeriesNamesUngrouped();
            }
        }
        
        log.debug("Found {} distinct series names from database (optimized)", sortedSeriesNames.size());
        
        // Calculate pagination
        int totalElements = sortedSeriesNames.size();
        List<String> pageSeriesNames;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            pageSeriesNames = sortedSeriesNames;
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            pageSeriesNames = sortedSeriesNames.subList(fromIndex, toIndex);
            actualPage = page;
            actualSize = size;
        }
        
        if (viewer.admin() && !pageSeriesNames.isEmpty()) {
            // An admin's series names come from SQL above; they match the books' series names exactly.
            // (Each series' books used to come from a query per series that Postgres rejected, so an
            // admin's series in one library all came back empty.)
            seriesBookIds = new HashMap<>();
            for (KomgaBookIndex.SeriesRow row : bookIndex.seriesRows(viewer.scope(), libraryId)) {
                seriesBookIds.computeIfAbsent(row.seriesName(), k -> new ArrayList<>()).add(row.id());
            }
        }

        List<KomgaSeriesDto> content = seriesBookIds != null ? seriesDtos(pageSeriesNames, seriesBookIds) : List.of();
        
        log.debug("Mapped {} series DTOs for this page", content.size());
        
        return KomgaPageableDto.<KomgaSeriesDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }

    /**
     * The series with these names, their books loaded by ID a batch at a time, the batch let go of
     * once its series are mapped, so even an unpaged list never holds the whole library.
     */
    private List<KomgaSeriesDto> seriesDtos(List<String> names, Map<String, List<Long>> seriesBookIds) {
        List<KomgaSeriesDto> content = new ArrayList<>();
        int from = 0;
        while (from < names.size()) {
            int to = from;
            List<Long> batch = new ArrayList<>();
            while (to < names.size()) {
                List<Long> ids = seriesBookIds.getOrDefault(names.get(to), List.of());
                if (!batch.isEmpty() && batch.size() + ids.size() > KomgaBookIndex.LOAD_BATCH) {
                    break;
                }
                batch.addAll(ids);
                to++;
            }
            Map<Long, BookEntity> books = new HashMap<>();
            bookIndex.load(batch).forEach(book -> books.put(book.getId(), book));
            for (String seriesName : names.subList(from, to)) {
                List<BookEntity> seriesBooks = seriesBookIds.getOrDefault(seriesName, List.of()).stream()
                        .map(books::get).filter(Objects::nonNull).toList();
                addSeries(content, seriesName, seriesBooks);
            }
            if (to < names.size()) {
                bookIndex.release();
            }
            from = to;
        }
        return content;
    }

    /** Adds the series, if it has books; a series that can't be mapped is logged and left out. */
    private void addSeries(List<KomgaSeriesDto> content, String seriesName, List<BookEntity> seriesBooks) {
        try {
            if (!seriesBooks.isEmpty()) {
                Long libId = seriesBooks.get(0).getLibrary().getId();
                KomgaSeriesDto seriesDto = komgaMapper.toKomgaSeriesDto(seriesName, libId, seriesBooks);
                if (seriesDto != null) {
                    content.add(seriesDto);
                }
            }
        } catch (Exception e) {
            log.error("Error mapping series: {}", seriesName, e);
        }
    }

    public KomgaSeriesDto getSeriesById(String seriesId) {
        // Parse seriesId to extract library and series name
        String[] parts = seriesId.split("-", 2);
        if (parts.length < 2) {
            throw new RuntimeException("Invalid series ID");
        }
        
        Long libraryId = Long.parseLong(parts[0]);
        String seriesSlug = parts[1];
        
        List<BookEntity> seriesBooks = bookIndex.load(
                seriesRows(viewer(), libraryId, seriesSlug).stream().map(KomgaBookIndex.SeriesRow::id).toList());
        
        if (seriesBooks.isEmpty()) {
            throw new RuntimeException("Series not found");
        }
        
        String seriesName = komgaMapper.getBookSeriesName(seriesBooks.get(0));
        
        return komgaMapper.toKomgaSeriesDto(seriesName, libraryId, seriesBooks);
    }

    public KomgaPageableDto<KomgaBookDto> getBooksBySeries(String seriesId, int page, int size, boolean unpaged) {
        // Parse seriesId to extract library and series name
        String[] parts = seriesId.split("-", 2);
        if (parts.length < 2) {
            throw new RuntimeException("Invalid series ID");
        }
        
        Long libraryId = Long.parseLong(parts[0]);
        String seriesSlug = parts[1];
        
        // The series' books in series order; only the page's are loaded whole.
        List<Long> seriesBooks = seriesRows(viewer(), libraryId, seriesSlug).stream()
                .sorted(Comparator.comparing((KomgaBookIndex.SeriesRow row) -> row.seriesNumber() != null ? row.seriesNumber() : 0f))
                .map(KomgaBookIndex.SeriesRow::id)
                .toList();
        
        // Handle unpaged mode
        int totalElements = seriesBooks.size();
        List<KomgaBookDto> content;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            // Return all books without pagination
            content = bookIndex.load(seriesBooks).stream()
                    .map(book -> komgaMapper.toKomgaBookDto(book))
                    .collect(Collectors.toList());
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            // Paginate
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            content = bookIndex.load(seriesBooks.subList(fromIndex, toIndex)).stream()
                    .map(book -> komgaMapper.toKomgaBookDto(book))
                    .collect(Collectors.toList());
            actualPage = page;
            actualSize = size;
        }
        
        return KomgaPageableDto.<KomgaBookDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }

    public KomgaPageableDto<KomgaBookDto> getAllBooks(Long libraryId, int page, int size) {
        // Paged in the database, in ID order: only the page's books are loaded.
        BrowseScope scope = viewer().scope();
        int totalElements = (int) bookIndex.count(scope, libraryId);
        int totalPages = (int) Math.ceil((double) totalElements / size);
        int fromIndex = Math.min(page * size, totalElements);
        int toIndex = Math.min(fromIndex + size, totalElements);
        List<Long> ids = toIndex > fromIndex ? bookIndex.idPage(scope, libraryId, fromIndex, toIndex - fromIndex) : List.of();
        
        List<KomgaBookDto> content = bookIndex.load(ids).stream()
                .map(book -> komgaMapper.toKomgaBookDto(book))
                .collect(Collectors.toList());
        
        return KomgaPageableDto.<KomgaBookDto>builder()
                .content(content)
                .number(page)
                .size(size)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(page == 0)
                .last(page >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }

    /** The books the user can see in a series of the library, by its ID's slug, in ID order. */
    private List<KomgaBookIndex.SeriesRow> seriesRows(Viewer viewer, Long libraryId, String seriesSlug) {
        return bookIndex.seriesRows(viewer.scope(), libraryId).stream()
                .filter(row -> NON_ALPHANUMERIC_PATTERN.matcher(row.seriesName().toLowerCase()).replaceAll("-").equals(seriesSlug))
                .toList();
    }

    public KomgaBookDto getBookById(Long bookId) {
        return komgaMapper.toKomgaBookDto(visibleBook(bookId));
    }

    public List<KomgaPageDto> getBookPages(Long bookId) {
        BookEntity book = visibleBook(bookId);
        
        BookMetadataEntity metadata = book.getMetadata();
        Integer pageCount = metadata != null && metadata.getPageCount() != null ? metadata.getPageCount() : 0;
        
        List<KomgaPageDto> pages = new ArrayList<>();
        if (pageCount > 0) {
            for (int i = 1; i <= pageCount; i++) {
                pages.add(KomgaPageDto.builder()
                        .number(i)
                        .fileName("page-" + i)
                        .mediaType("image/jpeg")
                        .build());
            }
        }
        
        return pages;
    }

    private Map<String, List<BookEntity>> groupBooksBySeries(List<BookEntity> books) {
        Map<String, List<BookEntity>> seriesMap = new HashMap<>();
        
        for (BookEntity book : books) {
            String seriesName = komgaMapper.getBookSeriesName(book);
            seriesMap.computeIfAbsent(seriesName, k -> new ArrayList<>()).add(book);
        }
        
        return seriesMap;
    }
    
    public KomgaPageableDto<KomgaCollectionDto> getCollections(int page, int size, boolean unpaged) {
        log.debug("Getting collections, page: {}, size: {}, unpaged: {}", page, size, unpaged);
        
        List<MagicShelf> magicShelves = magicShelfService.getUserShelves();
        log.debug("Found {} magic shelves", magicShelves.size());
        
        // Convert to collection DTOs - for now, series count is 0 since we don't have 
        // the series filter implementation
        List<KomgaCollectionDto> allCollections = magicShelves.stream()
                .map(shelf -> komgaMapper.toKomgaCollectionDto(shelf, 0))
                .sorted(Comparator.comparing(KomgaCollectionDto::getName))
                .collect(Collectors.toList());
        
        log.debug("Mapped to {} collection DTOs", allCollections.size());
        
        // Handle unpaged mode
        int totalElements = allCollections.size();
        List<KomgaCollectionDto> content;
        int actualPage;
        int actualSize;
        int totalPages;
        
        if (unpaged) {
            content = allCollections;
            actualPage = 0;
            actualSize = totalElements;
            totalPages = totalElements > 0 ? 1 : 0;
        } else {
            // Paginate
            totalPages = (int) Math.ceil((double) totalElements / size);
            int fromIndex = Math.min(page * size, totalElements);
            int toIndex = Math.min(fromIndex + size, totalElements);
            
            content = allCollections.subList(fromIndex, toIndex);
            actualPage = page;
            actualSize = size;
        }
        
        return KomgaPageableDto.<KomgaCollectionDto>builder()
                .content(content)
                .number(actualPage)
                .size(actualSize)
                .numberOfElements(content.size())
                .totalElements(totalElements)
                .totalPages(totalPages)
                .first(actualPage == 0)
                .last(totalElements == 0 || actualPage >= totalPages - 1)
                .empty(content.isEmpty())
                .build();
    }
    
    public Resource getBookPageImage(Long bookId, Integer pageNumber, boolean convertToPng) throws IOException {
        log.debug("Getting page {} from book {} (convert to PNG: {})", pageNumber, bookId, convertToPng);
        
        BookEntity book = bookRepository.findById(bookId)
                .orElseThrow(() -> new RuntimeException("Book not found: " + bookId));

        boolean isPDF = book.getPrimaryBookFile().getBookType() == BookFileType.PDF;
     
        // Stream the page to a ByteArrayOutputStream
        // streamPageImage will throw if page does not exist
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();

        // Make sure pages are cached
        if (isPDF) {
            pdfReaderService.getAvailablePages(bookId);
            pdfReaderService.streamPageImage(bookId, pageNumber, outputStream);
        } else {
            cbxReaderService.getAvailablePages(bookId);
            cbxReaderService.streamPageImage(bookId, pageNumber, outputStream);
        }
        
        byte[] imageData = outputStream.toByteArray();
        
        // If conversion to PNG is requested, convert the image
        if (convertToPng) {
            imageData = convertImageToPng(imageData);
        }
        
        return new ByteArrayResource(imageData);
    }
    
    private byte[] convertImageToPng(byte[] imageData) throws IOException {
        try (ByteArrayInputStream inputStream = new ByteArrayInputStream(imageData);
             ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            BufferedImage image = ImageIO.read(inputStream);
            if (image == null) {
                throw new IOException("Failed to read image data");
            }
            
            ImageIO.write(image, "png", outputStream);
            return outputStream.toByteArray();
        }
    }
}
