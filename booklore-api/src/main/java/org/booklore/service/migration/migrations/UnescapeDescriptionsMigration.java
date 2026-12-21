package org.booklore.service.migration.migrations;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.booklore.repository.BookMetadataRepository;
import org.booklore.service.migration.Migration;
import org.booklore.util.DescriptionFormatter;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Some descriptions were stored entity-escaped (&lt;p&gt;...), so their tags showed as text.
 * New saves are unescaped by BookMetadataEntity; this fixes the ones already stored. It is a
 * format fix, not a content change, so locked descriptions are fixed too. Book files keep their
 * copy until metadata is next written to them; reading them back is unescaped as it's saved.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UnescapeDescriptionsMigration implements Migration {

    private final BookMetadataRepository bookMetadataRepository;

    @Override
    public String getKey() {
        return "unescapeHtmlDescriptions";
    }

    @Override
    public String getDescription() {
        return "Unescape book descriptions stored as escaped HTML";
    }

    @Override
    public void execute() {
        List<Object[]> rows = bookMetadataRepository.findDescriptionsWithEscapedTags();
        int fixed = 0;
        for (Object[] row : rows) {
            Long bookId = (Long) row[0];
            String description = (String) row[1];
            String unescaped = DescriptionFormatter.unescapeEscapedHtml(description);
            if (unescaped != null && !unescaped.equals(description)) {
                bookMetadataRepository.updateDescription(bookId, unescaped);
                fixed++;
            }
        }
        log.info("Migration '{}': unescaped {} of {} candidate descriptions", getKey(), fixed, rows.size());
    }
}
