package org.booklore.service.opds;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.mapper.BookMapper;
import org.booklore.mapper.custom.BookLoreUserTransformer;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.GroupRule;
import org.booklore.model.dto.Library;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.BookLoreUserEntity;
import org.booklore.model.entity.MagicShelfEntity;
import org.booklore.repository.BookRepository;
import org.booklore.repository.MagicShelfRepository;
import org.booklore.repository.UserRepository;
import org.booklore.service.BookRuleEvaluatorService;
import org.booklore.service.progress.ReadingProgressService;
import org.booklore.service.restriction.ContentRestrictionService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.hibernate.JDBCException;
import org.hibernate.exception.DataException;
import org.hibernate.exception.SQLGrammarException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@RequiredArgsConstructor
@Service
public class MagicShelfBookService {

    private final MagicShelfRepository magicShelfRepository;
    private final BookRepository bookRepository;
    private final BookMapper bookMapper;
    private final UserRepository userRepository;
    private final BookLoreUserTransformer bookLoreUserTransformer;
    private final BookRuleEvaluatorService ruleEvaluatorService;
    private final ContentRestrictionService contentRestrictionService;
    private final ObjectMapper objectMapper;
    private final ReadingProgressService readingProgressService;
    private final PlatformTransactionManager transactionManager;

    /** Shelves whose rules the database refused, by shelf and rules, so each version is tried once. */
    private final Cache<String, Boolean> rulesRefused = Caffeine.newBuilder()
            .maximumSize(2_000)
            .expireAfterWrite(Duration.ofHours(12))
            .build();

    public Page<Book> getBooksByMagicShelfId(Long userId, Long magicShelfId, int page, int size) {
        MagicShelfEntity shelf = validateMagicShelfAccess(userId, magicShelfId);
        try {
            GroupRule groupRule = objectMapper.readValue(shelf.getFilterJson(), GroupRule.class);
            Specification<BookEntity> specification = ruleEvaluatorService.toSpecification(groupRule, userId);
            specification = specification.and(createLibraryFilterSpecification(userId));
            Pageable pageable = PageRequest.of(Math.max(page, 0), size);

            Page<BookEntity> booksPage = bookRepository.findAll(specification, pageable);

            List<BookEntity> filteredEntities = contentRestrictionService.applyRestrictions(booksPage.getContent(), userId);
            List<Book> books = filteredEntities.stream()
                    .map(bookMapper::toBook)
                    .map(book -> filterBook(book, userId))
                    .toList();
            readingProgressService.enrichBooksWithProgress(books, userId);
            return new PageImpl<>(books, pageable, booksPage.getTotalElements());
        } catch (Exception e) {
            log.error("Failed to parse or execute magic shelf rules", e);
            throw new RuntimeException("Failed to parse or execute magic shelf rules: " + e.getMessage(), e);
        }
    }

    public List<Long> getBookIdsByMagicShelfId(Long userId, Long magicShelfId) {
        return getBookIdsByMagicShelfId(userId, magicShelfId, Integer.MAX_VALUE);
    }

    public List<Long> getBookIdsByMagicShelfId(Long userId, Long magicShelfId, int limit) {
        MagicShelfEntity shelf = validateMagicShelfAccess(userId, magicShelfId);
        try {
            GroupRule groupRule = objectMapper.readValue(shelf.getFilterJson(), GroupRule.class);
            Specification<BookEntity> specification = ruleEvaluatorService.toSpecification(groupRule, userId);
            specification = specification.and(createLibraryFilterSpecification(userId));

            Pageable pageable = PageRequest.of(0, limit);
            Page<BookEntity> booksPage = bookRepository.findAll(specification, pageable);
            List<BookEntity> filtered = contentRestrictionService.applyRestrictions(booksPage.getContent(), userId);
            return filtered.stream().map(BookEntity::getId).toList();
        } catch (Exception e) {
            log.error("Failed to parse or execute magic shelf rules", e);
            throw new RuntimeException("Failed to parse or execute magic shelf rules: " + e.getMessage(), e);
        }
    }

    /**
     * The rules of every magic shelf the user sees in the web app (their own and public ones), as
     * queries, for the browse API's shelf facet. Library access and content restrictions are applied by
     * the browse scope, not here. A shelf whose rules can't be read is skipped and logged, so one broken
     * shelf can't break the filter list.
     */
    public Map<Long, Specification<BookEntity>> visibleShelfRules(Long userId) {
        Map<Long, Specification<BookEntity>> rules = new LinkedHashMap<>();
        List<MagicShelfEntity> shelves = new ArrayList<>(magicShelfRepository.findAllByUserId(userId));
        shelves.addAll(magicShelfRepository.findAllByIsPublicIsTrue());
        for (MagicShelfEntity shelf : shelves) {
            if (rules.containsKey(shelf.getId())) {
                continue;
            }
            try {
                rules.put(shelf.getId(), ruleSpecification(shelf, userId));
            } catch (RuntimeException e) {
                log.warn("Skipping magic shelf {}: its rules can't be read ({})", shelf.getId(), e.getMessage());
            }
        }
        return rules;
    }

    /**
     * One magic shelf's rules as a query, for the browse API. The web app's rule applies: the user's own
     * shelves and public ones (and any shelf, for an admin). Unlike the OPDS paths above, it doesn't need
     * the OPDS permission. Library access and content restrictions are applied by the browse scope.
     */
    public Specification<BookEntity> toSpecification(Long userId, Long magicShelfId) {
        MagicShelfEntity shelf = magicShelfRepository.findById(magicShelfId)
                .orElseThrow(() -> ApiError.MAGIC_SHELF_NOT_FOUND.createException(magicShelfId));
        boolean visible = shelf.isPublic() || shelf.getUserId().equals(userId) || isAdmin(userId);
        if (!visible) {
            throw ApiError.FORBIDDEN.createException("You are not allowed to access this magic shelf");
        }
        return ruleSpecification(shelf, userId);
    }

    private boolean isAdmin(Long userId) {
        return userId != null && userRepository.findById(userId)
                .map(user -> user.getPermissions() != null && user.getPermissions().isPermissionAdmin())
                .orElse(false);
    }

    private Specification<BookEntity> ruleSpecification(MagicShelfEntity shelf, Long userId) {
        GroupRule groupRule;
        try {
            groupRule = objectMapper.readValue(shelf.getFilterJson(), GroupRule.class);
        } catch (Exception e) {
            throw new IllegalStateException("Magic shelf " + shelf.getId() + " rules can't be read: " + e.getMessage(), e);
        }
        Specification<BookEntity> rules = ruleEvaluatorService.toMatchingIdsSpecification(groupRule, userId);
        return rulesRun(shelf, rules) ? rules : (root, query, cb) -> cb.disjunction();
    }

    /**
     * Whether the database runs this shelf's rules. One shelf whose query fails would otherwise fail the
     * whole filter list and sidebar counts, since they share a transaction: such a shelf shows no books
     * instead. Checked once per version of the rules, in a transaction of its own. Only an error in the
     * query itself counts; anything else (a busy connection pool, say) leaves the shelf as it is.
     */
    boolean rulesRun(MagicShelfEntity shelf, Specification<BookEntity> rules) {
        String key = shelf.getId() + ":" + Objects.hashCode(shelf.getFilterJson());
        Boolean refused = rulesRefused.getIfPresent(key);
        if (refused != null) {
            return !refused;
        }
        TransactionTemplate separate = new TransactionTemplate(transactionManager);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        separate.setReadOnly(true);
        try {
            separate.executeWithoutResult(status -> bookRepository.exists(rules));
            rulesRefused.put(key, false);
            return true;
        } catch (RuntimeException e) {
            JDBCException sqlError = findCause(e, SQLGrammarException.class);
            if (sqlError == null) {
                sqlError = findCause(e, DataException.class);
            }
            if (sqlError == null) {
                log.debug("Couldn't check magic shelf {}'s rules: {}", shelf.getId(), e.getMessage());
                return true;
            }
            log.warn("Magic shelf {} shows no books: the database can't run its rules ({})", shelf.getId(), sqlError.getMessage());
            rulesRefused.put(key, true);
            return false;
        }
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }

    public String getMagicShelfName(Long magicShelfId) {
        return magicShelfRepository.findById(magicShelfId)
                .map(s -> s.getName() + " - Magic Shelf")
                .orElse("Magic Shelf Books");
    }

    private MagicShelfEntity validateMagicShelfAccess(Long userId, Long magicShelfId) {
        MagicShelfEntity shelf = magicShelfRepository.findById(magicShelfId)
                .orElseThrow(() -> ApiError.MAGIC_SHELF_NOT_FOUND.createException(magicShelfId));

        if (userId == null) {
            if (!shelf.isPublic()) {
                throw ApiError.FORBIDDEN.createException("You are not allowed to access this magic shelf");
            }
            return shelf;
        }

        BookLoreUserEntity entity = userRepository.findById(userId)
                .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));

        if (entity.getPermissions() == null ||
                (!entity.getPermissions().isPermissionAccessOpds() && !entity.getPermissions().isPermissionAdmin())) {
            throw ApiError.FORBIDDEN.createException("You are not allowed to access this resource");
        }

        boolean isOwner = shelf.getUserId().equals(userId);
        boolean isPublic = shelf.isPublic();
        boolean isAdmin = entity.getPermissions().isPermissionAdmin();

        if (!isOwner && !isPublic && !isAdmin) {
            throw ApiError.FORBIDDEN.createException("You are not allowed to access this magic shelf");
        }

        return shelf;
    }

    private Specification<BookEntity> createLibraryFilterSpecification(Long userId) {
        return (root, query, cb) -> {
            BookLoreUserEntity entity = userRepository.findById(userId)
                    .orElseThrow(() -> ApiError.USER_NOT_FOUND.createException(userId));

            BookLoreUser user = bookLoreUserTransformer.toDTO(entity);

            if (user.getPermissions() != null && user.getPermissions().isAdmin()) {
                return cb.conjunction();
            }

            Set<Long> userLibraryIds = user.getAssignedLibraries().stream()
                    .map(Library::getId)
                    .collect(Collectors.toSet());

            return root.get("library").get("id").in(userLibraryIds);
        };
    }

    private Book filterBook(Book dto, Long userId) {
        if (dto.getShelves() != null && userId != null) {
            dto.setShelves(dto.getShelves().stream()
                    .filter(shelf -> userId.equals(shelf.getUserId()))
                    .collect(Collectors.toSet()));
        }
        return dto;
    }
}
