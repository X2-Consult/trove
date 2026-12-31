package org.booklore.mapper;

import org.booklore.model.dto.Shelf;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.entity.ShelfEntity;
import org.hibernate.Hibernate;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.Set;

@Mapper(componentModel = "spring")
public interface ShelfMapper {

    @Mapping(source = "user.id", target = "userId")
    @Mapping(source = "public", target = "publicShelf")
    @Mapping(target = "bookCount", expression = "java(bookCount(shelfEntity))")
    Shelf toShelf(ShelfEntity shelfEntity);

    /**
     * How many books the shelf holds. If its books aren't loaded, they're counted in the database
     * rather than loaded: each book in the book list carries its shelves, and loading a whole shelf
     * for every page or batch of books cost the full list at 60,000 books most of its time.
     */
    default int bookCount(ShelfEntity shelf) {
        Set<BookEntity> books = shelf.getBookEntities();
        if (books == null) {
            return 0;
        }
        return Hibernate.isInitialized(books) ? books.size() : Hibernate.size(books);
    }
}
