package org.booklore.model.dto.browse;

import java.util.Map;

/**
 * The sidebar's numbers for the signed-in user: all their books, those on none of their shelves, the
 * books in each library, on each of their shelves and in each magic shelf they can see (keyed by id),
 * and how many series the books make up.
 */
public record BookCounts(
        long allBooks,
        long unshelved,
        Map<Long, Long> libraries,
        Map<Long, Long> shelves,
        Map<Long, Long> magicShelves,
        int series
) {
}
