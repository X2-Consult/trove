package org.booklore.controller;

import org.booklore.config.security.annotation.CheckBookAccess;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/** Endpoints that once served any book or bookdrop file to any logged-in user keep their checks. */
class EndpointAccessAnnotationsTest {

    private static Method method(Class<?> type, String name) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(m -> m.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void bookdropCoversNeedBookdropAccess() {
        PreAuthorize check = method(BookMediaController.class, "getBookdropCover").getAnnotation(PreAuthorize.class);
        assertThat(check).isNotNull();
        assertThat(check.value()).isEqualTo("@securityUtil.canAccessBookdrop() or @securityUtil.isAdmin()");
    }

    @Test
    void reviewEndpointsCheckTheBook() {
        for (String name : new String[]{"listByBook", "refreshReviews", "deleteAllByBookId"}) {
            CheckBookAccess check = method(BookReviewController.class, name).getAnnotation(CheckBookAccess.class);
            assertThat(check).as(name).isNotNull();
            assertThat(check.bookIdParam()).as(name).isEqualTo("bookId");
        }
    }
}
