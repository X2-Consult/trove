package org.booklore.model.entity;

import jakarta.persistence.*;
import lombok.*;

import java.util.List;
import java.util.Objects;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "author")
public class AuthorEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name")
    private String name;

    // Kept in step with the name (see computeSortName); V20 fills it for existing authors.
    @Column(name = "sort_name")
    private String sortName;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "asin", length = 20)
    private String asin;

    @Column(name = "goodreads_id", length = 20)
    private String goodreadsId;

    @Column(name = "openlibrary_id", length = 20)
    private String openlibraryId;

    @Column(name = "name_locked", nullable = false)
    private boolean nameLocked;

    @Column(name = "description_locked", nullable = false)
    private boolean descriptionLocked;

    @Column(name = "asin_locked", nullable = false)
    private boolean asinLocked;

    @Column(name = "photo_locked", nullable = false)
    private boolean photoLocked;

    @ManyToMany(mappedBy = "authors", fetch = FetchType.LAZY)
    private List<BookMetadataEntity> bookMetadataEntityList;

    /** Sets the sort name from the name, before every insert and update. */
    @PrePersist
    @PreUpdate
    public void computeSortName() {
        sortName = surnameFirst(name);
    }

    /**
     * The name the book list's "Author (surname)" sort orders by, lower case with the last word
     * first: "Ann Lee Smith" becomes "smith, ann lee". The V20 migration applies the same rule in SQL.
     */
    public static String surnameFirst(String name) {
        if (name == null) {
            return null;
        }
        String[] parts = name.trim().split("\\s+");
        String sortName = parts.length < 2
                ? name.trim()
                : parts[parts.length - 1] + ", " + String.join(" ", java.util.Arrays.copyOf(parts, parts.length - 1));
        sortName = sortName.toLowerCase(java.util.Locale.ROOT);
        return sortName.length() > 255 ? sortName.substring(0, 255) : sortName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AuthorEntity that)) return false;
        return id != null && Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
