package org.booklore.model.dto;

import lombok.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EpubMetadata {
    private Long bookId;
    private String title;
    private String subtitle;
    private String publisher;
    private LocalDate publishedDate;
    private String description;
    private String seriesName;
    private Float seriesNumber;
    private Integer seriesTotal;
    private String isbn13;
    private String isbn10;
    private Integer pageCount;
    private String language;
    private String asin;
    private Double amazonRating;
    private Integer amazonReviewCount;
    private String goodreadsId;
    private String comicvineId;
    private Double goodreadsRating;
    private Integer goodreadsReviewCount;
    private String hardcoverId;
    private Double hardcoverRating;
    private Integer hardcoverReviewCount;
    private String googleId;
    private String ranobedbId;
    private String applebooksId;
    private String smashwordsId;
    private Double ranobedbRating;
    private Double applebooksRating;
    private Double smashwordsRating;
    private List<String> authors;
    private Set<String> categories;
}
