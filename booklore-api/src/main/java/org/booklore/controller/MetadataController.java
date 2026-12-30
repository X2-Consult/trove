package org.booklore.controller;

import org.booklore.config.security.annotation.CheckBookAccess;
import org.booklore.exception.ApiError;
import org.booklore.mapper.BookMetadataMapper;
import org.booklore.model.MetadataUpdateContext;
import org.booklore.model.MetadataUpdateWrapper;
import org.booklore.model.dto.BookMetadata;
import org.booklore.model.dto.IdentifierConflictGroup;
import org.booklore.model.dto.request.IsbnLookupRequest;
import org.booklore.model.dto.request.*;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.enums.MetadataProvider;
import org.booklore.model.enums.MetadataReplaceMode;
import org.booklore.repository.BookRepository;
import org.booklore.service.metadata.BookMetadataService;
import org.booklore.service.metadata.BookMetadataUpdater;
import org.booklore.service.metadata.IdentifierConflictService;
import org.booklore.service.metadata.IdentifierRepairService;
import org.booklore.service.metadata.MetadataManagementService;
import org.booklore.service.browse.MetadataValueService;
import org.booklore.model.dto.browse.MetadataValues;
import org.booklore.model.enums.MergeMetadataType;
import org.booklore.service.metadata.MetadataMatchService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.AllArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;

@RestController
@RequestMapping("/api/v1/books")
@AllArgsConstructor
@Tag(name = "Book Metadata", description = "Endpoints for managing book metadata, covers, and metadata operations")
public class MetadataController {

    private final BookMetadataService bookMetadataService;
    private final BookMetadataUpdater bookMetadataUpdater;
    private final BookMetadataMapper bookMetadataMapper;
    private final MetadataMatchService metadataMatchService;
    private final BookRepository bookRepository;
    private final MetadataManagementService metadataManagementService;
    private final MetadataValueService metadataValueService;
    private final AuditService auditService;
    private final IdentifierConflictService identifierConflictService;
    private final IdentifierRepairService identifierRepairService;

    @Operation(summary = "List shared ASINs and ISBNs", description = "ASINs and ISBNs held by more than one book in a library where those books aren't the same work (different Goodreads IDs or titles). Usually a bundle's or sibling volume's identifier copied onto the wrong book. Requires admin.")
    @ApiResponse(responseCode = "200", description = "Conflicting identifier groups, largest first")
    @GetMapping("/metadata/identifier-conflicts")
    @PreAuthorize("@securityUtil.isAdmin()")
    public List<IdentifierConflictGroup> getIdentifierConflicts() {
        return identifierConflictService.findAllConflicts();
    }

    @Operation(summary = "Start a shared-identifier repair dry run", description = "Asks Amazon which book owns each shared ASIN/ISBN and works out which books it should be cleared from. Runs in the background and changes nothing; poll the GET endpoint for the result. Requires admin.")
    @ApiResponse(responseCode = "200", description = "Dry run started (or already running)")
    @PostMapping("/metadata/identifier-conflicts/repair-plan")
    @PreAuthorize("@securityUtil.isAdmin()")
    public IdentifierRepairService.PlanStatus startIdentifierRepairPlan() {
        return identifierRepairService.startPlan();
    }

    @Operation(summary = "Get the shared-identifier repair dry run", description = "Progress of the latest dry run, with the plan once it has finished. Requires admin.")
    @ApiResponse(responseCode = "200", description = "Dry run progress and plan")
    @GetMapping("/metadata/identifier-conflicts/repair-plan")
    @PreAuthorize("@securityUtil.isAdmin()")
    public IdentifierRepairService.PlanStatus getIdentifierRepairPlan() {
        return identifierRepairService.planStatus();
    }

    @Operation(summary = "Clear shared identifiers", description = "Clears each approved ASIN/ISBN from its book (locked fields are skipped). Returns the IDs of the books that changed, which should then be re-fetched. Requires admin.")
    @ApiResponse(responseCode = "200", description = "IDs of the books whose identifiers were cleared")
    @PostMapping("/metadata/identifier-conflicts/repair")
    @PreAuthorize("@securityUtil.isAdmin()")
    public List<Long> repairIdentifiers(@RequestBody @Valid IdentifierRepairRequest request) {
        return identifierRepairService.apply(request);
    }

    @Operation(summary = "Get prospective metadata for a book", description = "Fetch prospective metadata for a book by its ID. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "200", description = "Prospective metadata returned successfully")
    @PostMapping(value = "/{bookId}/metadata/prospective", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    @CheckBookAccess(bookIdParam = "bookId")
    public Flux<BookMetadata> getMetadataList(
            @Parameter(description = "Fetch metadata request") @RequestBody(required = false) FetchMetadataRequest fetchMetadataRequest,
            @Parameter(description = "ID of the book") @PathVariable Long bookId) {
        return bookMetadataService.getProspectiveMetadataListForBookId(bookId, fetchMetadataRequest);
    }

    @Operation(summary = "Update book metadata", description = "Update metadata for a book. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "200", description = "Metadata updated successfully")
    @PutMapping("/{bookId}/metadata")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    @CheckBookAccess(bookIdParam = "bookId")
    public ResponseEntity<BookMetadata> updateMetadata(
            @Parameter(description = "Metadata update wrapper") @RequestBody MetadataUpdateWrapper metadataUpdateWrapper,
            @Parameter(description = "ID of the book") @PathVariable long bookId,
            @Parameter(description = "Merge categories") @RequestParam(defaultValue = "false") boolean mergeCategories,
            @Parameter(description = "Replace mode") @RequestParam(defaultValue = "REPLACE_ALL") MetadataReplaceMode replaceMode) {
        BookEntity bookEntity = bookRepository.findAllWithMetadataByIds(java.util.Collections.singleton(bookId)).stream()
                .findFirst()
                .orElseThrow(() -> ApiError.BOOK_NOT_FOUND.createException(bookId));

        MetadataUpdateContext context = MetadataUpdateContext.builder()
                .bookEntity(bookEntity)
                .metadataUpdateWrapper(metadataUpdateWrapper)
                .updateThumbnail(true)
                .mergeCategories(mergeCategories)
                .replaceMode(replaceMode)
                .mergeMoods(false)
                .mergeTags(false)
                .allowIdentifierConflicts(true)
                .build();

        bookMetadataUpdater.setBookMetadata(context);
        bookRepository.save(bookEntity);
        auditService.log(AuditAction.METADATA_UPDATED, "Book", bookId, "Updated metadata for book: " + bookEntity.getMetadata().getTitle());
        BookMetadata bookMetadata = bookMetadataMapper.toBookMetadata(bookEntity.getMetadata(), true);
        return ResponseEntity.ok(bookMetadata);
    }

    @Operation(summary = "Bulk edit book metadata", description = "Bulk update metadata for multiple books. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "204", description = "Bulk metadata updated successfully")
    @PutMapping("/bulk-edit-metadata")
    @PreAuthorize("@securityUtil.canBulkEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Void> bulkEditMetadata(@Parameter(description = "Bulk metadata update request") @RequestBody BulkMetadataUpdateRequest bulkMetadataUpdateRequest) {
        boolean mergeCategories = bulkMetadataUpdateRequest.isMergeCategories();
        boolean mergeMoods = bulkMetadataUpdateRequest.isMergeMoods();
        boolean mergeTags = bulkMetadataUpdateRequest.isMergeTags();
        bookMetadataService.bulkUpdateMetadata(bulkMetadataUpdateRequest, mergeCategories, mergeMoods, mergeTags);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Toggle all metadata locks", description = "Toggle all metadata locks for books. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "200", description = "Metadata locks toggled successfully")
    @PutMapping("/metadata/toggle-all-lock")
    @PreAuthorize("@securityUtil.canBulkLockUnlockMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<List<BookMetadata>> toggleAllMetadata(@Parameter(description = "Toggle all lock request") @RequestBody ToggleAllLockRequest request) {
        return ResponseEntity.ok(bookMetadataService.toggleAllLock(request));
    }

    @Operation(summary = "Toggle field locks for metadata", description = "Toggle field locks for book metadata. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "200", description = "Field locks toggled successfully")
    @PutMapping("/metadata/toggle-field-locks")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<List<BookMetadata>> toggleFieldLocks(@Parameter(description = "Toggle field locks request") @RequestBody ToggleFieldLocksRequest request) {
        bookMetadataService.toggleFieldLocks(request.getBookIds(), request.getFieldActions());
        return ResponseEntity.ok().build();
    }

    @Operation(summary = "Recalculate metadata match scores", description = "Recalculate match scores for all metadata. Requires admin.")
    @ApiResponse(responseCode = "204", description = "Match scores recalculated successfully")
    @PostMapping("/metadata/recalculate-match-scores")
    @PreAuthorize("@securityUtil.isAdmin()")
    public ResponseEntity<Void> recalculateMatchScores() {
        metadataMatchService.recalculateAllMatchScores();
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Consolidate metadata", description = "Merge metadata values. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "204", description = "Metadata consolidated successfully")
    @PostMapping("/metadata/manage/consolidate")
    @PreAuthorize("@securityUtil.canBulkEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Void> mergeMetadata(@Parameter(description = "Merge metadata request") @Validated @RequestBody MergeMetadataRequest request) {
        metadataManagementService.consolidateMetadata(request.getMetadataType(), request.getTargetValues(), request.getValuesToMerge());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "List metadata values", description = "Each author, genre, mood, tag, series, publisher and language as written, "
            + "with how many books you can see have it, most first. Spellings that differ only in case are listed apart. For the metadata manager.")
    @ApiResponse(responseCode = "200", description = "The values of each kind")
    @GetMapping("/metadata/manage/values")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.canBulkEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<MetadataValues> getMetadataValues() {
        return ResponseEntity.ok(metadataValueService.values());
    }

    public record MetadataBookCountRequest(MergeMetadataType metadataType, List<String> values) {
    }

    @Operation(summary = "Count books with metadata values", description = "How many books you can see have any of the given values "
            + "(at most 20,000) of one kind, as written. For the books a merge or delete in the metadata manager changes.")
    @ApiResponse(responseCode = "200", description = "The number of books")
    @PostMapping("/metadata/manage/book-count")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.canBulkEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Long> countBooksWithMetadataValues(@RequestBody MetadataBookCountRequest request) {
        return ResponseEntity.ok(metadataValueService.bookCount(request.metadataType(), request.values()));
    }

    @Operation(summary = "Delete metadata values", description = "Delete metadata values. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "204", description = "Metadata deleted successfully")
    @PostMapping("/metadata/manage/delete")
    @PreAuthorize("@securityUtil.canBulkEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Void> deleteMetadata(@Parameter(description = "Delete metadata request") @Validated @RequestBody DeleteMetadataRequest request) {
        metadataManagementService.deleteMetadata(request.getMetadataType(), request.getValuesToDelete());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Lookup metadata by ISBN", description = "Fetch metadata for a book by ISBN. Requires library management permission or admin.")
    @ApiResponse(responseCode = "200", description = "Metadata found")
    @ApiResponse(responseCode = "404", description = "No metadata found for the given ISBN")
    @PostMapping("/metadata/isbn-lookup")
    @PreAuthorize("@securityUtil.canManageLibrary() or @securityUtil.isAdmin()")
    public ResponseEntity<BookMetadata> lookupByIsbn(@RequestBody IsbnLookupRequest request) {
        BookMetadata metadata = bookMetadataService.lookupByIsbn(request);
        if (metadata == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(metadata);
    }

    @Operation(summary = "Get detailed metadata from provider", description = "Fetch full metadata details for a specific item from a provider. Requires metadata edit permission or admin.")
    @ApiResponse(responseCode = "200", description = "Detailed metadata returned successfully")
    @GetMapping("/metadata/detail/{provider}/{providerItemId}")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<BookMetadata> getDetailedProviderMetadata(
            @Parameter(description = "Metadata provider") @PathVariable MetadataProvider provider,
            @Parameter(description = "Provider-specific item ID") @PathVariable String providerItemId) {
        BookMetadata metadata = bookMetadataService.getDetailedProviderMetadata(provider, providerItemId);
        if (metadata == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(metadata);
    }
}

