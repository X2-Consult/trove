package org.booklore.config.security.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Sends {@code Content-Security-Policy: default-src 'none'} with every image Trove serves: covers,
 * thumbnails, author photos, bookdrop covers, comic pages and embedded audiobook art, for the web
 * app, OPDS, Komga and Kobo alike.
 * <p>
 * These images come from book files and metadata sources, not from Trove, so one can be an SVG or
 * an HTML page claiming to be an image. Opened directly in a browser, on Trove's own origin, it
 * could then run script and read the login token. The policy stops it running anything, and an
 * {@code <img>} tag is unaffected.
 */
@Component
public class ImageContentSecurityFilter extends OncePerRequestFilter {

    static final String POLICY = "default-src 'none'";

    private static final Pattern IMAGE_PATH = Pattern.compile(
            "^(/api/v1/media/.*"
                    + "|/api/v1/audiobooks/\\d+/cover"
                    + "|/api/v[12]/opds/\\d+/cover"
                    + "|/komga/api/v1/(books|series)/[^/]+/thumbnail"
                    + "|/komga/api/v1/books/[^/]+/pages/[^/]+"
                    + "|/api/kobo/[^/]+/v1/books/[^/]+/.*/image\\.jpg)$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        if (isImagePath(request.getRequestURI())) {
            response.setHeader("Content-Security-Policy", POLICY);
        }
        filterChain.doFilter(request, response);
    }

    static boolean isImagePath(String path) {
        return path != null && IMAGE_PATH.matcher(path).matches();
    }
}
