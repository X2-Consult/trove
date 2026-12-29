package org.booklore.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.booklore.config.security.service.AuthenticationService;
import org.booklore.model.dto.Book;
import org.booklore.model.dto.browse.SeriesPage;
import org.booklore.service.browse.SeriesBrowseService;
import org.booklore.service.series.SeriesGrouping;
import org.booklore.service.series.SeriesService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/v1/series")
@Tag(name = "Series", description = "The library's series, and putting same-name books into one series by hand")
public class SeriesController {

    private final SeriesService seriesService;
    private final SeriesBrowseService seriesBrowseService;
    private final AuthenticationService authenticationService;

    public record BookIdsRequest(List<Long> bookIds) {
    }

    @Operation(summary = "List series", description = "Every series of the books you can see, with a key that stays the same while the series does "
            + "(gr:<Goodreads series ID>, amzn:<series ASIN>, manual:<series group> or name:<name>|<author>) and a display name that adds the author where two series share a name.")
    @ApiResponse(responseCode = "200", description = "Series returned")
    @GetMapping
    public ResponseEntity<List<SeriesGrouping.Group>> getSeries() {
        return ResponseEntity.ok(seriesService.getSeries(authenticationService.getAuthenticatedUser()));
    }

    @Operation(summary = "Page through series", description = "The series browser's page of series of the books you can see: each series' book count, "
            + "how many you have read, your status for it, its authors, when you last read and when it last had a book added, the books its card shows "
            + "and your next unread book in it. The books those cards show come in 'books'.")
    @ApiResponse(responseCode = "200", description = "Page of series returned")
    @GetMapping("/page")
    public ResponseEntity<SeriesPage> getSeriesPage(
            @Parameter(description = "Text to find in the series' display name or an author") @RequestParam(required = false) String query,
            @Parameter(description = "all, not-started, in-progress, completed or abandoned") @RequestParam(required = false, defaultValue = "all") String status,
            @Parameter(description = "name-asc, name-desc, book-count, progress, recently-read or recently-added") @RequestParam(required = false, defaultValue = "name-asc") String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size) {
        return ResponseEntity.ok(seriesBrowseService.page(query, status, sort, page, size));
    }

    @Operation(summary = "Books with a series name", description = "The books you can see whose series name is this one, ignoring case and spacing: "
            + "every series of that name, for the series page.")
    @ApiResponse(responseCode = "200", description = "Books returned")
    @GetMapping("/books")
    public ResponseEntity<List<Book>> getBooksNamed(@RequestParam String name) {
        return ResponseEntity.ok(seriesBrowseService.booksNamed(name));
    }

    @Operation(summary = "Put books in one series", description = "Makes these books, which must share a series name, one series of their own. "
            + "Used both to split books off a series and to merge two series.")
    @ApiResponse(responseCode = "200", description = "The new series group")
    @PostMapping("/group")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Map<String, String>> group(@RequestBody BookIdsRequest request) {
        String group = seriesService.groupTogether(authenticationService.getAuthenticatedUser(), request.bookIds());
        return ResponseEntity.ok(Map.of("seriesGroup", group));
    }

    @Operation(summary = "Undo putting books in one series", description = "Lets these books' series be worked out from their series IDs and authors again.")
    @ApiResponse(responseCode = "204", description = "Cleared")
    @PostMapping("/ungroup")
    @PreAuthorize("@securityUtil.canEditMetadata() or @securityUtil.isAdmin()")
    public ResponseEntity<Void> ungroup(@RequestBody BookIdsRequest request) {
        seriesService.ungroup(authenticationService.getAuthenticatedUser(), request.bookIds());
        return ResponseEntity.noContent().build();
    }
}
