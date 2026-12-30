package org.booklore.service.browse;

import org.springframework.data.jpa.domain.Specification;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

public record FacetDef<E>(
        String key,
        String title,
        FacetFilter<E> filter,
        List<FacetValueSource<E>> groupBy,
        boolean searchable,
        FacetValueSource<E> range,
        List<String> listed,
        boolean allValues,
        Function<BrowseScope, Map<String, Specification<E>>> extraValues,
        boolean ignoresCase,
        boolean oneValuePerBook
) {

    /**
     * A facet of names. Its filter ignores case, so values that differ only in case are counted as
     * one, under their most common spelling: the count is then the number of books the value finds.
     */
    public static <E> FacetDef<E> names(String key, String title, FacetFilter<E> filter, FacetValueSource<E> value) {
        return new FacetDef<>(key, title, filter, List.of(value), true, null, List.of(), false, null, true, false);
    }

    @SafeVarargs
    public static <E> FacetDef<E> values(String key, String title, FacetFilter<E> filter, FacetValueSource<E>... sources) {
        return new FacetDef<>(key, title, filter, List.of(sources), false, null, List.of(), false, null, false, false);
    }

    public static <E> FacetDef<E> number(String key, String title, FacetFilter<E> filter, FacetValueSource<E> value) {
        return new FacetDef<>(key, title, filter, List.of(), false, value, List.of(), false, null, false, false);
    }

    public static <E> FacetDef<E> choices(String key, String title, FacetFilter<E> filter, String... values) {
        return new FacetDef<>(key, title, filter, List.of(), false, null, List.of(values), false, null, false, false);
    }

    public FacetDef<E> banded(List<String> bands) {
        return new FacetDef<>(key, title, filter, groupBy, searchable, range, bands, allValues, extraValues, ignoresCase, oneValuePerBook);
    }

    /**
     * A facet with one value per book, such as a rating band or the read status. Several selected
     * values find books with any of them, whatever the filter logic: no book has two, so "and" would
     * find none. The book list's own filters work this way.
     */
    public FacetDef<E> anyOf() {
        return new FacetDef<>(key, title, filter, groupBy, searchable, range, listed, allValues, extraValues, ignoresCase, true);
    }

    public FacetDef<E> uncapped() {
        return new FacetDef<>(key, title, filter, groupBy, searchable, range, listed, true, extraValues, ignoresCase, oneValuePerBook);
    }

    public FacetDef<E> withExtraValues(Function<BrowseScope, Map<String, Specification<E>>> values) {
        return new FacetDef<>(key, title, filter, groupBy, searchable, range, listed, allValues, values, ignoresCase, oneValuePerBook);
    }
}
