package org.booklore.service.metadata.smashwords;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Comparator;
import java.util.List;

/**
 * One book from Smashwords' catalogue dump, keeping only what Trove uses. The dump has one JSON
 * object per line; this is also the form stored in the local index, so unknown fields are dropped.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record SmashwordsBook(
        String id,
        String title,
        List<Contributor> contributors,
        String isbn13,
        Language language,
        @JsonProperty("long_description") String longDescription,
        @JsonProperty("short_description") String shortDescription,
        List<Category> categories,
        List<Series> series,
        Publisher publisher,
        @JsonProperty("publication_date") Long publicationDate,
        @JsonProperty("original_publication_date") Long originalPublicationDate,
        @JsonProperty("cover_url") String coverUrl,
        Boolean published,
        /** Average rating out of 5, on the few books that have been rated. */
        Double rating,
        @JsonProperty("ratingCount") Integer ratingCount,
        /** Smashwords' own mark for a box set or bundle; some box sets don't have it, and their titles say so instead. */
        @JsonProperty("box_set") Boolean boxSet) {

    public SmashwordsBook(String id, String title, List<Contributor> contributors, String isbn13, Language language,
                          String longDescription, String shortDescription, List<Category> categories, List<Series> series,
                          Publisher publisher, Long publicationDate, Long originalPublicationDate, String coverUrl, Boolean published) {
        this(id, title, contributors, isbn13, language, longDescription, shortDescription, categories, series, publisher,
                publicationDate, originalPublicationDate, coverUrl, published, null, null, null);
    }

    /** The authors (role A01) in their listed order; the editors (B01) when there's no author, as for anthologies. */
    public List<String> authorNames() {
        List<String> authors = namesWithRole("A01");
        return authors.isEmpty() ? namesWithRole("B01") : authors;
    }

    private List<String> namesWithRole(String role) {
        if (contributors == null) {
            return List.of();
        }
        return contributors.stream()
                .filter(c -> c != null && role.equals(c.role()) && c.account() != null
                        && c.account().displayName() != null && !c.account().displayName().isBlank())
                .sorted(Comparator.comparing(c -> c.ord() == null ? Integer.MAX_VALUE : c.ord()))
                .map(c -> c.account().displayName().strip())
                .distinct()
                .toList();
    }

    /** ONIX contributor role: A01 author, B01 editor, B06 translator, A12 illustrator... */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Contributor(Account account, String role, Integer ord) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Account(@JsonProperty("display_name") String displayName) {
    }

    /** {@code isoCode} is ISO 639-2, bibliographic form ("eng", "ger", "fre"). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Language(@JsonProperty("iso_code") String isoCode, String name) {
    }

    /** A category with its ancestors, top first: "General" under Fiction > Women's fiction. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Category(String name, List<Category> parents) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Series(String name, String number) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Publisher(@JsonProperty("display_name") String displayName) {
    }
}
