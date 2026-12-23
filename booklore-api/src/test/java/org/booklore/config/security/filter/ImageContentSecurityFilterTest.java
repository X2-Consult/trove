package org.booklore.config.security.filter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class ImageContentSecurityFilterTest {

    private String policy(String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new ImageContentSecurityFilter().doFilter(request, response, new MockFilterChain());
        return response.getHeader("Content-Security-Policy");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/media/book/12/cover",
            "/api/v1/media/book/12/audiobook-thumbnail",
            "/api/v1/media/bookdrop/3/cover",
            "/api/v1/media/author/7/photo",
            "/api/v1/media/book/12/cbx/pages/4",
            "/api/v1/audiobooks/12/cover",
            "/api/v1/opds/12/cover",
            "/api/v2/opds/12/cover",
            "/komga/api/v1/books/12/thumbnail",
            "/komga/api/v1/series/abc/thumbnail",
            "/komga/api/v1/books/12/pages/3",
            "/api/kobo/tok/v1/books/BL-abc/thumbnail/200/300/false/image.jpg",
            "/api/kobo/tok/v1/books/BL-abc/2/thumbnail/200/300/80/true/image.jpg",
    })
    void imagesCannotRunAnything(String uri) throws Exception {
        assertThat(policy(uri)).isEqualTo(ImageContentSecurityFilter.POLICY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/books/12",
            "/api/v1/audiobooks/12/stream",
            "/api/v1/opds/catalog",
            "/komga/api/v1/books/12",
            "/komga/api/v1/books/12/pages",
            "/api/kobo/tok/v1/library/sync",
            "/index.html",
    })
    void otherResponsesAreLeftAlone(String uri) throws Exception {
        assertThat(policy(uri)).isNull();
    }

    @Test
    void nullPathIsNotAnImage() {
        assertThat(ImageContentSecurityFilter.isImagePath(null)).isFalse();
    }
}
