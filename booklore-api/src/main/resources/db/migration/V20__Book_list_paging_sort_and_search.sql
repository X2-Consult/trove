-- What the server-side (paged) book list needs to sort and search the way the web app does.

-- "Author (surname)" sort: lower-case name with the last word first. The app fills it
-- (populateAuthorSortNames once, then on every save of an author).
ALTER TABLE author ADD COLUMN IF NOT EXISTS sort_name VARCHAR(255);

-- Natural ordering for text sorts, so "Part 2" comes before "Part 10". Needs a Postgres built with
-- ICU; without it the collation is skipped and text sorts use the database's own ordering.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_collation WHERE collprovider = 'i') THEN
        CREATE COLLATION IF NOT EXISTS trove_natural (provider = icu, locale = 'und-u-kn');
    END IF;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'Natural sort collation not created: %', SQLERRM;
END
$$;

-- Trigram index so "contains" searches of the search text don't read every row. pg_trgm is a
-- trusted extension, which the database owner can create; if it can't be, search still works,
-- just without the index.
DO $$
BEGIN
    CREATE EXTENSION IF NOT EXISTS pg_trgm;
EXCEPTION WHEN OTHERS THEN
    RAISE NOTICE 'pg_trgm extension not created: %', SQLERRM;
END
$$;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm') THEN
        CREATE INDEX IF NOT EXISTS idx_book_metadata_search_text_trgm
            ON book_metadata USING gin (search_text gin_trgm_ops);
    END IF;
END
$$;
