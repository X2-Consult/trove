-- Smashwords ID, rating and number of ratings, from the Smashwords metadata source, each with its
-- own lock like the other providers' fields. The ID lets a refresh find the same book again.
ALTER TABLE "book_metadata"
    ADD COLUMN IF NOT EXISTS "smashwords_id" VARCHAR(100),
    ADD COLUMN IF NOT EXISTS "smashwords_rating" DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS "smashwords_review_count" INTEGER,
    ADD COLUMN IF NOT EXISTS "smashwords_id_locked" BOOLEAN DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS "smashwords_rating_locked" BOOLEAN DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS "smashwords_review_count_locked" BOOLEAN DEFAULT FALSE;
