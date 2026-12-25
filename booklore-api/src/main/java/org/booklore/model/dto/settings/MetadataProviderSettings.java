package org.booklore.model.dto.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class MetadataProviderSettings {
    private Amazon amazon;
    private Google google;
    private Goodreads goodReads;
    private Hardcover hardcover;
    private OpenLibrary openLibrary;
    private Comicvine comicvine;
    private Ranobedb ranobedb;
    private Douban douban;
    @JsonProperty("lubimyczytac")
    private Lubimyczytac lubimyczytac;
    private Audible audible;
    private Bookshelf bookshelf;
    private AppleBooks appleBooks;
    private Smashwords smashwords;

    @Data
    public static class Amazon {
        private boolean enabled;
        private String cookie;
        private String domain;
    }

    @Data
    public static class Google {
        private boolean enabled;
        private String language;
        private String apiKey;
    }

    @Data
    public static class Goodreads {
        private boolean enabled;
    }

    @Data
    public static class Hardcover {
        private boolean enabled;
        private String apiKey;
    }

    @Data
    public static class OpenLibrary {
        private boolean enabled;
    }

    @Data
    public static class Comicvine {
        private boolean enabled;
        private String apiKey;
    }

    @Data
    public static class AppleBooks {
        private boolean enabled;
        /** Which Apple Books store to search (two-letter country code); US when empty. */
        private String country;
    }

    /** Searched in a local copy of Smashwords' daily catalogue dump; see SmashwordsCatalog. */
    @Data
    public static class Smashwords {
        private boolean enabled;
    }

    @Data
    public static class Ranobedb {
        private boolean enabled;
    }

    @Data
    public static class Douban {
        private boolean enabled;
    }

    @Data
    public static class Lubimyczytac {
        private boolean enabled;
    }

    @Data
    public static class Audible {
        private boolean enabled;
        private String domain;
    }

    @Data
    public static class Bookshelf {
        private boolean enabled;
        private String apiKey;
    }
}
