-- Books that hold several books: box sets, omnibus editions, bundles. NULL until decided; Trove
-- sets it to true when it can tell (the title says so, or the file's contents list the books it
-- holds), and a choice made in the metadata editor is kept. Metadata matching then looks for a
-- box set rather than refusing one.
ALTER TABLE "book_metadata"
    ADD COLUMN IF NOT EXISTS "box_set" BOOLEAN DEFAULT NULL,
    ADD COLUMN IF NOT EXISTS "box_set_locked" BOOLEAN DEFAULT false;
