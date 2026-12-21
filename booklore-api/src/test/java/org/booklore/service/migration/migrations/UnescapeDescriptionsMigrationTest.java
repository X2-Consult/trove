package org.booklore.service.migration.migrations;

import org.booklore.repository.BookMetadataRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class UnescapeDescriptionsMigrationTest {

    @Test
    void unescapesOnlyEscapedDescriptions() {
        BookMetadataRepository repository = mock(BookMetadataRepository.class);
        when(repository.findDescriptionsWithEscapedTags()).thenReturn(List.of(
                new Object[]{1L, "&lt;p&gt;Rowan and Piper share an apartment.&lt;/p&gt;\n&lt;p&gt;It&rsquo;s a line.&lt;/p&gt;"},
                new Object[]{2L, "<p>Real HTML that mentions &lt;p&gt;</p>"},
                new Object[]{3L, "x &lt; y"}));

        new UnescapeDescriptionsMigration(repository).execute();

        verify(repository).updateDescription(1L, "<p>Rowan and Piper share an apartment.</p>\n<p>It’s a line.</p>");
        verify(repository, times(1)).updateDescription(anyLong(), anyString());
    }
}
