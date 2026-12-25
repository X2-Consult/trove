package org.booklore.service.migration.migrations;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.repository.BookMetadataRepository;
import org.booklore.service.metadata.BoxSets;
import org.booklore.service.migration.Migration;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Marks the books already here whose title or subtitle says they're a box set, omnibus or bundle,
 * as saving their metadata now does. Reads the database only; the Find Box Sets task also looks at
 * file names and contents.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MarkBoxSetsFromTitlesMigration implements Migration {

    private final BookMetadataRepository bookMetadataRepository;

    @Override
    public String getKey() {
        return "markBoxSetsFromTitles";
    }

    @Override
    public String getDescription() {
        return "Mark books whose titles say they're box sets";
    }

    @Override
    public void execute() {
        List<Object[]> rows = bookMetadataRepository.findUndecidedBoxSetRows();
        int marked = 0;
        for (Object[] row : rows) {
            if (BoxSets.saysSo((String) row[1], (String) row[2])) {
                marked += bookMetadataRepository.markBoxSet((Long) row[0]);
            }
        }
        log.info("Migration '{}': marked {} of {} books as box sets", getKey(), marked, rows.size());
    }
}
