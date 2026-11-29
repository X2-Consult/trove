-- When a user's password was last changed. Login tokens (access, media) issued before this are
-- refused, so changing a password signs out every other session instead of leaving them valid
-- until they expire. NULL means never changed since this column was added: nothing is refused.
ALTER TABLE "users"
    ADD COLUMN IF NOT EXISTS "credentials_changed_at" TIMESTAMP;
