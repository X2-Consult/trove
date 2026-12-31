package org.booklore.service.book;

import org.booklore.mapper.ComicMetadataMapper;
import org.booklore.mapper.v2.BookMapperV2;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.ComicMetadata;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.ComicMetadataEntity;
import org.booklore.repository.BookRepository;
import org.booklore.repository.ComicMetadataRepository;
import org.booklore.service.restriction.ContentRestrictionService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@RequiredArgsConstructor
@Service
public class BookQueryService {

    private final BookRepository bookRepository;
    private final BookMapperV2 bookMapperV2;
    private final ContentRestrictionService contentRestrictionService;
    private final ComicMetadataRepository comicMetadataRepository;
    private final ComicMetadataMapper comicMetadataMapper;

    // Book ids per comic metadata lookup, so the query stays a modest IN list for any library size.
    static final int COMIC_LOOKUP_BATCH = 1000;

    /**
     * A batch of the book list ({@link BookListService}): the books with these ids, in id order, in
     * the list view unless descriptions are wanted. With a user id, that user's content restrictions
     * apply. {@code withComicData} is {@link #bookIdsWithComicMetadata()}, passed in so it's read once
     * for the whole list.
     */
    public List<Book> getListBooksByIds(List<Long> ids, boolean includeDescription, Long restrictedUserId, Set<Long> withComicData) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<BookEntity> books = new ArrayList<>(bookRepository.findAllForListByIds(ids));
        books.sort(Comparator.comparing(BookEntity::getId));
        if (restrictedUserId != null) {
            books = contentRestrictionService.applyRestrictions(books, restrictedUserId);
        }
        Map<Long, ComicMetadata> comics = findComicMetadata(books, withComicData);
        boolean stripForListView = !includeDescription;
        return books.stream()
                .map(book -> mapBookToDto(book, comics.get(book.getId()), includeDescription, restrictedUserId, stripForListView))
                .collect(Collectors.toList());
    }

    /** The ids of the books that have comic metadata. */
    public Set<Long> bookIdsWithComicMetadata() {
        return new HashSet<>(comicMetadataRepository.findAllBookIds());
    }

    public List<BookEntity> findAllWithMetadataByIds(Set<Long> bookIds) {
        return bookRepository.findAllWithMetadataByIds(bookIds);
    }

    /** Books by id, loaded the way the book list loads them, for the browse API. */
    public List<BookEntity> findAllForListByIds(Collection<Long> bookIds) {
        return bookIds.isEmpty() ? List.of() : bookRepository.findAllForListByIds(bookIds);
    }

    /**
     * A page of books matching the specification, in its order. Two steps: the page's ids and the total
     * first, which stays cheap with any filter or sort, then those books in full. Paging a query that
     * also fetches collections would make Hibernate load every match and page in memory.
     */
    public Page<Book> findBooksPaged(Specification<BookEntity> spec, Pageable pageable, Long userId) {
        Page<BookIdProjection> page = bookRepository.findBy(spec, query -> query.as(BookIdProjection.class).page(pageable));
        List<Long> ids = page.getContent().stream().map(BookIdProjection::getId).toList();
        Map<Long, BookEntity> booksById = findAllForListByIds(ids).stream()
                .collect(Collectors.toMap(BookEntity::getId, book -> book));
        List<BookEntity> ordered = ids.stream().map(booksById::get).filter(Objects::nonNull).toList();
        return new PageImpl<>(mapBooksToDto(ordered, false, userId, true), pageable, page.getTotalElements());
    }

    interface BookIdProjection {
        Long getId();
    }

    public List<Book> mapEntitiesToDto(List<BookEntity> entities, boolean includeDescription, Long userId) {
        return mapBooksToDto(entities, includeDescription, userId, !includeDescription);
    }

    public List<BookEntity> getAllFullBookEntities() {
        return bookRepository.findAllFullBooks();
    }

    public void saveAll(List<BookEntity> books) {
        bookRepository.saveAll(books);
    }

    private List<Book> mapBooksToDto(List<BookEntity> books, boolean includeDescription, Long userId, boolean stripForListView) {
        Map<Long, ComicMetadata> comics = findComicMetadata(books);
        return books.stream()
                .map(book -> mapBookToDto(book, comics.get(book.getId()), includeDescription, userId, stripForListView))
                .collect(Collectors.toList());
    }

    /**
     * The comic metadata of whichever of these books have any. Most libraries have little or none, so
     * this first asks the comic metadata table which books have it, then loads just those of these
     * books, in batches. A library without comics costs one query that returns nothing; reading the
     * metadata through each book instead ran one query per book.
     */
    Map<Long, ComicMetadata> findComicMetadata(List<BookEntity> books) {
        if (books.isEmpty()) {
            return Map.of();
        }
        return findComicMetadata(books, bookIdsWithComicMetadata());
    }

    private Map<Long, ComicMetadata> findComicMetadata(List<BookEntity> books, Set<Long> withComicData) {
        if (books.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = books.stream().map(BookEntity::getId).filter(withComicData::contains).toList();
        Map<Long, ComicMetadata> comics = new HashMap<>();
        for (int from = 0; from < ids.size(); from += COMIC_LOOKUP_BATCH) {
            List<Long> batch = ids.subList(from, Math.min(ids.size(), from + COMIC_LOOKUP_BATCH));
            for (ComicMetadataEntity comic : comicMetadataRepository.findAllByBookIds(batch)) {
                comics.put(comic.getBookId(), comicMetadataMapper.toComicMetadata(comic));
            }
        }
        return comics;
    }

    private Book mapBookToDto(BookEntity bookEntity, ComicMetadata comic, boolean includeDescription, Long userId, boolean stripForListView) {
        Book dto = bookMapperV2.toDTO(bookEntity);
        if (dto.getMetadata() != null) {
            dto.getMetadata().setComicMetadata(comic);
        }

        if (!includeDescription && dto.getMetadata() != null) {
            dto.getMetadata().setDescription(null);
        }

        if (dto.getShelves() != null && userId != null) {
            dto.setShelves(dto.getShelves().stream()
                    .filter(shelf -> userId.equals(shelf.getUserId()))
                    .collect(Collectors.toSet()));
        }

        if (stripForListView) {
            stripFieldsForListView(dto);
        }

        return dto;
    }

    private void stripFieldsForListView(Book dto) {
        dto.setLibraryPath(null);

        BookMetadata m = dto.getMetadata();
        if (m != null) {
            // Compute allMetadataLocked before stripping lock flags
            m.setAllMetadataLocked(computeAllMetadataLocked(m));

            // Strip lock flags
            m.setTitleLocked(null);
            m.setSubtitleLocked(null);
            m.setPublisherLocked(null);
            m.setPublishedDateLocked(null);
            m.setDescriptionLocked(null);
            m.setSeriesNameLocked(null);
            m.setSeriesNumberLocked(null);
            m.setSeriesTotalLocked(null);
            m.setIsbn13Locked(null);
            m.setIsbn10Locked(null);
            m.setAsinLocked(null);
            m.setGoodreadsIdLocked(null);
            m.setComicvineIdLocked(null);
            m.setHardcoverIdLocked(null);
            m.setHardcoverBookIdLocked(null);
            m.setDoubanIdLocked(null);
            m.setGoogleIdLocked(null);
            m.setPageCountLocked(null);
            m.setLanguageLocked(null);
            m.setAmazonRatingLocked(null);
            m.setAmazonReviewCountLocked(null);
            m.setGoodreadsRatingLocked(null);
            m.setGoodreadsReviewCountLocked(null);
            m.setHardcoverRatingLocked(null);
            m.setHardcoverReviewCountLocked(null);
            m.setDoubanRatingLocked(null);
            m.setDoubanReviewCountLocked(null);
            m.setLubimyczytacIdLocked(null);
            m.setLubimyczytacRatingLocked(null);
            m.setRanobedbIdLocked(null);
            m.setApplebooksIdLocked(null);
            m.setSmashwordsIdLocked(null);
            m.setRanobedbRatingLocked(null);
            m.setApplebooksRatingLocked(null);
            m.setSmashwordsRatingLocked(null);
            m.setAudibleIdLocked(null);
            m.setAudibleRatingLocked(null);
            m.setAudibleReviewCountLocked(null);
            m.setApplebooksReviewCountLocked(null);
            m.setSmashwordsReviewCountLocked(null);
            m.setExternalUrlLocked(null);
            m.setCoverLocked(null);
            m.setAudiobookCoverLocked(null);
            m.setAuthorsLocked(null);
            m.setCategoriesLocked(null);
            m.setMoodsLocked(null);
            m.setTagsLocked(null);
            m.setReviewsLocked(null);
            m.setNarratorLocked(null);
            m.setAbridgedLocked(null);
            m.setBoxSetLocked(null);
            m.setAgeRatingLocked(null);
            m.setContentRatingLocked(null);

            // Strip external IDs
            m.setAsin(null);
            m.setGoodreadsId(null);
            m.setComicvineId(null);
            m.setHardcoverId(null);
            m.setHardcoverBookId(null);
            m.setGoogleId(null);
            m.setLubimyczytacId(null);
            m.setRanobedbId(null);
            m.setApplebooksId(null);
            m.setSmashwordsId(null);
            m.setAudibleId(null);
            m.setDoubanId(null);

            // Strip unused detail fields
            m.setSubtitle(null);
            m.setSeriesTotal(null);
            m.setAbridged(null);
            m.setExternalUrl(null);
            m.setThumbnailUrl(null);
            m.setProvider(null);
            if (m.getAudiobookMetadata() != null) {
                m.getAudiobookMetadata().setChapters(null);
            }
            m.setBookReviews(null);

            // Strip unused ratings
            m.setDoubanRating(null);
            m.setDoubanReviewCount(null);
            m.setAudibleRating(null);
            m.setAudibleReviewCount(null);
            m.setApplebooksReviewCount(null);
            m.setSmashwordsReviewCount(null);
            m.setLubimyczytacRating(null);

            // Strip empty metadata collections
            if (m.getMoods() != null && m.getMoods().isEmpty()) m.setMoods(null);
            if (m.getTags() != null && m.getTags().isEmpty()) m.setTags(null);
            if (m.getAuthors() != null && m.getAuthors().isEmpty()) m.setAuthors(null);
            if (m.getCategories() != null && m.getCategories().isEmpty()) m.setCategories(null);

            // Strip ComicMetadata fields
            ComicMetadata cm = m.getComicMetadata();
            if (cm != null) {
                // Strip comic lock flags
                cm.setIssueNumberLocked(null);
                cm.setVolumeNameLocked(null);
                cm.setVolumeNumberLocked(null);
                cm.setStoryArcLocked(null);
                cm.setStoryArcNumberLocked(null);
                cm.setAlternateSeriesLocked(null);
                cm.setAlternateIssueLocked(null);
                cm.setImprintLocked(null);
                cm.setFormatLocked(null);
                cm.setBlackAndWhiteLocked(null);
                cm.setMangaLocked(null);
                cm.setReadingDirectionLocked(null);
                cm.setWebLinkLocked(null);
                cm.setNotesLocked(null);
                cm.setCreatorsLocked(null);
                cm.setPencillersLocked(null);
                cm.setInkersLocked(null);
                cm.setColoristsLocked(null);
                cm.setLetterersLocked(null);
                cm.setCoverArtistsLocked(null);
                cm.setEditorsLocked(null);
                cm.setCharactersLocked(null);
                cm.setTeamsLocked(null);
                cm.setLocationsLocked(null);

                // Strip non-filter detail fields
                cm.setIssueNumber(null);
                cm.setVolumeName(null);
                cm.setVolumeNumber(null);
                cm.setStoryArc(null);
                cm.setStoryArcNumber(null);
                cm.setAlternateSeries(null);
                cm.setAlternateIssue(null);
                cm.setImprint(null);
                cm.setFormat(null);
                cm.setBlackAndWhite(null);
                cm.setManga(null);
                cm.setReadingDirection(null);
                cm.setWebLink(null);
                cm.setNotes(null);
            }
        }

        // Strip empty book-level collections
        if (dto.getAlternativeFormats() != null && dto.getAlternativeFormats().isEmpty()) dto.setAlternativeFormats(null);
        if (dto.getSupplementaryFiles() != null && dto.getSupplementaryFiles().isEmpty()) dto.setSupplementaryFiles(null);
    }

    private boolean computeAllMetadataLocked(BookMetadata m) {
        // The locks Trove stores (BookSortRegistry.METADATA_LOCK_FIELDS). The DTO's Douban and external
        // URL locks have no column, so they're always empty; counting them made this always false.
        Boolean[] bookLocks = {
                m.getTitleLocked(), m.getSubtitleLocked(), m.getPublisherLocked(),
                m.getPublishedDateLocked(), m.getDescriptionLocked(), m.getSeriesNameLocked(),
                m.getSeriesNumberLocked(), m.getSeriesTotalLocked(), m.getIsbn13Locked(),
                m.getIsbn10Locked(), m.getAsinLocked(), m.getGoodreadsIdLocked(),
                m.getComicvineIdLocked(), m.getHardcoverIdLocked(), m.getHardcoverBookIdLocked(),
                m.getGoogleIdLocked(), m.getPageCountLocked(),
                m.getLanguageLocked(), m.getAmazonRatingLocked(), m.getAmazonReviewCountLocked(),
                m.getGoodreadsRatingLocked(), m.getGoodreadsReviewCountLocked(),
                m.getHardcoverRatingLocked(), m.getHardcoverReviewCountLocked(),
                m.getLubimyczytacIdLocked(), m.getLubimyczytacRatingLocked(),
                m.getRanobedbIdLocked(), m.getRanobedbRatingLocked(),
                m.getAudibleIdLocked(), m.getAudibleRatingLocked(), m.getAudibleReviewCountLocked(),
                m.getApplebooksIdLocked(), m.getApplebooksRatingLocked(), m.getApplebooksReviewCountLocked(),
                m.getSmashwordsIdLocked(), m.getSmashwordsRatingLocked(), m.getSmashwordsReviewCountLocked(),
                m.getCoverLocked(), m.getAudiobookCoverLocked(),
                m.getAuthorsLocked(), m.getCategoriesLocked(), m.getMoodsLocked(),
                m.getTagsLocked(), m.getReviewsLocked(), m.getNarratorLocked(),
                m.getAbridgedLocked(), m.getBoxSetLocked(), m.getAgeRatingLocked(), m.getContentRatingLocked()
        };

        boolean hasAnyLock = false;
        for (Boolean lock : bookLocks) {
            if (Boolean.TRUE.equals(lock)) {
                hasAnyLock = true;
            } else {
                return false;
            }
        }
        return hasAnyLock;
    }
}
