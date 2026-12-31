package org.booklore.service.book;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.Library;
import org.booklore.model.dto.Shelf;
import org.booklore.model.entity.UserBookFileProgressEntity;
import org.booklore.model.entity.UserBookProgressEntity;
import org.booklore.repository.BookRepository;
import org.booklore.service.progress.ReadingProgressService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The book list ({@code GET /api/v1/books}): every book the user can see, with their reading progress
 * and their own shelves. It's built a batch of books at a time, so the endpoint can write each batch
 * out as it's ready and the whole library is never in memory at once. At 60,000 books the list is
 * about 65 MB of JSON; built whole, it took over 2 GB of memory.
 */
@Service
@RequiredArgsConstructor
public class BookListService {

    /** Books per batch: enough to keep the queries few, small enough to keep memory flat. */
    static final int BATCH_SIZE = 500;

    private final AuthenticationService authenticationService;
    private final BookRepository bookRepository;
    private final BookQueryService bookQueryService;
    private final ReadingProgressService readingProgressService;
    private final BookService bookService;
    private final EntityManager entityManager;

    /** The whole list at once, for callers that need it as a list. */
    @Transactional(readOnly = true)
    public List<Book> books(boolean includeDescription) {
        List<Book> books = new ArrayList<>();
        forEachBatch(includeDescription, books::addAll);
        return books;
    }

    @Transactional(readOnly = true)
    public void forEachBatch(boolean includeDescription, Consumer<List<Book>> batches) {
        forEachBatch(includeDescription, BATCH_SIZE, batches);
    }

    /**
     * Hands over the list a batch at a time, in id order. The persistence context is cleared after
     * each batch so the books already handed over don't pile up in it; that's safe here because the
     * transaction only reads.
     */
    @Transactional(readOnly = true)
    public void forEachBatch(boolean includeDescription, int batchSize, Consumer<List<Book>> batches) {
        BookLoreUser user = authenticationService.getAuthenticatedUser();
        boolean admin = user.getPermissions().isAdmin();
        List<Long> ids = admin ? bookRepository.findListedBookIds() : idsInLibraries(user);
        if (ids.isEmpty()) {
            return;
        }
        // Admins see everything; anyone else has their content restrictions applied.
        Long restrictedUserId = admin ? null : user.getId();
        Set<Long> withComicData = bookQueryService.bookIdsWithComicMetadata();
        for (int from = 0; from < ids.size(); from += batchSize) {
            List<Long> batch = ids.subList(from, Math.min(ids.size(), from + batchSize));
            List<Book> books = bookQueryService.getListBooksByIds(batch, includeDescription, restrictedUserId, withComicData);
            addUserData(books, user, includeDescription);
            batches.accept(books);
            entityManager.clear();
        }
    }

    private List<Long> idsInLibraries(BookLoreUser user) {
        Set<Long> libraryIds = user.getAssignedLibraries().stream().map(Library::getId).collect(Collectors.toSet());
        return libraryIds.isEmpty() ? List.of() : bookRepository.findListedBookIdsByLibraryIds(libraryIds);
    }

    /** The user's reading progress and their own shelves, as the list has always shown them. */
    private void addUserData(List<Book> books, BookLoreUser user, boolean includeDescription) {
        if (books.isEmpty()) {
            return;
        }
        Set<Long> ids = books.stream().map(Book::getId).collect(Collectors.toSet());
        Map<Long, UserBookProgressEntity> progress = readingProgressService.fetchUserProgress(user.getId(), ids);
        Map<Long, UserBookFileProgressEntity> fileProgress = readingProgressService.fetchUserFileProgress(user.getId(), ids);
        for (Book book : books) {
            readingProgressService.enrichBookWithProgress(book, progress.get(book.getId()), fileProgress.get(book.getId()));
            Set<Shelf> shelves = bookService.filterShelvesByUserId(book.getShelves(), user.getId());
            book.setShelves(!includeDescription && shelves != null && shelves.isEmpty() ? null : shelves);
        }
    }
}
