package org.booklore.service.migration.migrations;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.model.entity.AuthorEntity;
import org.booklore.repository.AuthorRepository;
import org.booklore.service.migration.Migration;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * Fills author.sort_name (added by V20) for the authors already stored. New and renamed authors
 * get theirs from AuthorEntity on save.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PopulateAuthorSortNamesMigration implements Migration {

    private final AuthorRepository authorRepository;

    @Override
    public String getKey() {
        return "populateAuthorSortNames";
    }

    @Override
    public String getDescription() {
        return "Fill the surname-first sort name of every author";
    }

    @Override
    public void execute() {
        List<Object[]> authors = authorRepository.findAllIdsNamesAndSortNames();
        int updated = 0;
        for (Object[] row : authors) {
            String sortName = AuthorEntity.surnameFirst((String) row[1]);
            if (!Objects.equals(sortName, row[2])) {
                authorRepository.updateSortName((Long) row[0], sortName);
                updated++;
            }
        }
        log.info("Migration '{}': set the sort name of {} of {} authors", getKey(), updated, authors.size());
    }
}
