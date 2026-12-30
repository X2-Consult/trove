package org.booklore.model.dto.browse;

import java.util.List;

/** The metadata manager's values of each kind, as written, with the number of books that have each. */
public record MetadataValues(List<ValueCount> authors, List<ValueCount> categories, List<ValueCount> moods,
                             List<ValueCount> tags, List<ValueCount> series, List<ValueCount> publishers,
                             List<ValueCount> languages) {

    public record ValueCount(String value, long count) {
    }
}
