package org.booklore.controller;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;

class AudiobookReaderControllerCoverTypeTest {

    @ParameterizedTest
    @CsvSource({
            "image/jpeg, image/jpeg",
            "image/jpg, image/jpeg",
            "IMAGE/PNG, image/png",
            "' image/webp ', image/webp",
            "image/gif; charset=binary, image/gif",
            "image/bmp, image/bmp",
    })
    void rasterImageTypesArePassedOn(String claimed, String expected) {
        assertThat(AudiobookReaderController.coverMediaType(claimed)).isEqualTo(MediaType.parseMediaType(expected));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"text/html", "image/svg+xml", "application/xhtml+xml", "text/xml", "not a type", "image/"})
    void anythingElseIsSentAsADownload(String claimed) {
        assertThat(AudiobookReaderController.coverMediaType(claimed)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
    }
}
