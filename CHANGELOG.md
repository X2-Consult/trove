# Changelog

Curated, human-readable record of notable changes in this fork, distinct from
the git commit history (which is the authoritative record of *exactly* what
changed, line by line — see `git log`). This file tracks the *why* and the
bigger picture, updated as we go.

## 2026-11-30 — Sign-in security fixes

### Security
- **OIDC account takeover fixed.** Signing in with OIDC used to fall back
  to the Trove account with the same username. The username claim
  (`preferred_username`) is often one people can pick themselves, so anyone
  with an account at the provider could sign in as another OIDC user or as
  a local account, the admin included. This happened even with account
  linking turned off, as long as auto-provisioning was on. Now an account
  tied to an OIDC identity at the configured provider only ever opens for
  that identity. A matching subject from a *different* issuer doesn't
  count, since subjects are only unique per provider. Any other account
  is linked only on an email the provider has verified that matches the
  account's. The flag must vouch for that exact address, so an
  admin-mapped email claim such as `mail` isn't taken as verified. A
  local account also needs linking enabled. Accounts OIDC created before
  subjects were stored, or that are bound to a provider that's no longer
  configured, re-link on a verified matching email. Otherwise the sign-in
  is refused, with a message saying what an admin can do.
- **Password guessing is rate limited everywhere.** OPDS, the Komga API,
  KOReader and password changes now use the web login's limits. They used
  to allow unlimited attempts. Limits are counted per address and username
  (5), per address (10) and per username from anywhere (50). An IPv6
  address counts as its /64. Each attempt is counted *before* the
  password is checked, so parallel guesses can't slip through. Addresses
  a user has signed in from (remembered for 30 days) aren't affected by
  the per-username limit, so strangers can't lock the owner out of their
  usual address. A device repeating the same wrong password counts once,
  so it doesn't block everyone else behind the same NAT. Refused attempts
  are audited once per address every 15 minutes, and usernames are stored
  only as hashes.
- **Changing a password signs out every other session.** Refresh tokens
  are revoked, access and image tokens issued earlier are refused, and
  open WebSocket connections that used them are closed. This applies
  whether you change it yourself or an admin changes it for you. The
  session that made the change gets new tokens and stays signed in,
  including an admin resetting their own password from User Management.
- **Refresh tokens are stored as hashes** and can only be redeemed once.
  Two requests sending the same token at once (two tabs waking up
  together) both get the same new pair for 15 seconds, instead of one of
  them signing the user out. A shorter OIDC session duration now holds
  across refreshes; it used to become 30 days after the first one. A
  revoked or expired refresh token can no longer be used to sign the user
  out everywhere.
- **API tokens can't read other credentials.** They're refused on
  settings, the Kobo, KOReader and OPDS accounts, email settings,
  Hardcover settings, API tokens, audit and server logs, the file-system
  browser, and admin endpoints.
- **Password checks take the same time for every account.** OIDC-only
  mode gives every refused password sign-in the same answer, so it
  doesn't reveal which usernames are admins. Accounts created by OIDC or
  remote auth, which have no real password, now cost a full BCrypt check
  like any other, so timing doesn't reveal them.
- **Remote (forward-auth) login only trusts the proxy.** The `Remote-*`
  headers are accepted only from `REMOTE_AUTH_TRUSTED_PROXIES` (IP
  addresses or CIDR ranges, not hostnames), checked against the address
  that actually connected; a forged `X-Forwarded-For` doesn't help. The
  default is this machine only. **A proxy in another container or on
  another machine needs its address added**, or remote logins are
  refused. Before this, anything that reached Trove directly could sign in
  as any user by sending a header.
- **Remote login works with ordinary header names again.** Headers were
  looked up in a map that's case-sensitive, so a proxy sending
  `Remote-User` (rather than `remote-user`) was ignored.
- **The web app keeps its access token on Trove.** After a 401 from any
  other site it used to retry the request with the token attached. Now
  it only does that for Trove's own API. A request that fails because a
  newer token was stored meanwhile (a password change, another tab's
  refresh) is retried with that token instead of signing out. A refused
  logout no longer loops.
- Error responses no longer include internal details, the dev request log
  masks Kobo sync tokens, and the audit log's GeoIP cache has a size
  limit.

## 2026-09-13 — Renamed to Trove

### Changed
- **The project is now Trove** (*Your library. Your server. Your books.*),
  at `github.com/X2-Consult/trove`. New logo, favicons, app icons and header
  wordmark; every translation, email, OPDS title, log line and doc page says
  Trove. Code names stay as they were (`org.booklore`, `booklore-api`,
  `booklore-ui`) so fixes from other BookLore forks still port cleanly.
- **Install layout** — new native installs use `/opt/trove`, `/srv/trove`,
  `/etc/trove/trove.env`, a `trove` database and role, and `trove` /
  `trove-ui` services. The Docker image is `ghcr.io/x2-consult/trove`.
  `TROVE_*` environment variables replace `BOOKLORE_*`, which still work.
- **Login tokens** are issued as `trove`; tokens issued as `booklore` stay
  valid, so nobody is signed out by the upgrade. Kobo and KOReader devices
  keep syncing without re-pairing.
- **kepubify and ffprobe** now download from their own upstream releases,
  each checked against a pinned SHA-256 before it's run.

### Added
- **`scripts/migrate-to-trove.sh`** moves a native BookLore install to the
  Trove layout: checkout, data, settings, database, services (with drop-ins
  such as JVM settings), the in-app update rule, stored library paths and
  the git remote. `--dry-run` shows the plan; it backs everything up first,
  undoes itself if a step fails, and `--rollback` restores the old layout.
  `deploy.sh` keeps updating installs that haven't migrated yet.

## 2026-09-04 / 2026-09-13 — Security, memory and metadata

### Changed
- **Security fixes ported from Grimmory** — books opened in the reader can
  no longer reach the login token; refresh tokens can't be used as access
  tokens; cover downloads from user-supplied URLs can't reach this server
  or the LAN; KOReader passwords compare in constant time; several OPDS,
  Kobo and task access-control gaps are closed; error messages and logs no
  longer leak internals.
- **Lower memory use** — Shenandoah compact GC settings that hand unused
  heap back to the OS, capped PDF render resolution, and closed file
  streams during scans.
- **Metadata fetching** — Amazon and GoodReads pages load in a headless
  browser on native installs, with request spacing and cool-downs, so bulk
  fetches get past bot checks; GoodReads series names and ASINs, and Google
  Books rate limits, are handled properly.

## 2026-08-01 / 2026-08-02

### Added
- **PostgreSQL support** — the project's database layer, schema migrations,
  and every Docker/Podman/Helm example were ported from MariaDB to
  PostgreSQL, which is now the only supported database.
- **Native (non-Docker) install & deploy tooling** — `install.sh` sets up a
  full native install (Java, Node, PostgreSQL, systemd services, reverse
  proxy + TLS via Caddy or nginx/certbot). Supports both a **dev mode**
  (hot reload via `gradlew bootRun` + `ng serve`) and a **production mode**
  (Angular build embedded into a compiled backend jar, single `java -jar`
  process — mirrors what the official Dockerfile does for the container
  image). `deploy.sh` pulls and applies code changes to an existing install,
  rebuilding for production mode automatically when needed.
- **Local documentation archive** — the original docs site
  (`booklore.org/docs`) went offline when the upstream project was
  abandoned; a full local copy now lives at `/docs` in the app itself
  (`booklore-ui/public/docs/`), archived from the last available Wayback
  Machine snapshot, with all in-app doc links repointed to it.
- **Bookshelf metadata provider** — added `bookshelf.nz` (a companion
  catalogue site) as a new metadata source, following the existing
  `BookParser` plugin pattern: ISBN/ASIN direct lookup with search
  fallback, `X-Catalog-Api-Key` auth header, settings UI to
  enable/configure it.
- **Bookdrop reprocess & bulk auto-apply** — Bookdrop's review screen
  previously fetched metadata exactly once automatically with no way to
  retry or pick a different source, and required opening every file
  individually even when a match was obviously correct. Added:
  - a per-file "Refetch metadata" control with a provider dropdown
    (reprocess with current Quick Book Match settings, or pull from one
    specific provider)
  - a match-confidence score (title/author similarity between the file's
    own metadata and the fetched result) shown as a badge per file
  - a bulk "Auto-Apply Matches" action with a configurable confidence
    threshold that applies fetched metadata for every file at or above it
    in one click, leaving low-confidence files for manual review

### Fixed
- Bookdrop metadata (`original_metadata`/`fetched_metadata` and similar
  nullable JSON columns) failing to persist on Postgres — Hibernate needed
  explicit `@JdbcTypeCode(SqlTypes.JSON)` on these fields to bind `NULL`
  correctly against native Postgres `json` columns.
- `install.sh` permission-denied writing `ALLOWED_ORIGINS` during
  reverse-proxy setup (`sed -i` needs write access to the containing
  directory, not just the file, to create its temp file).
- `deploy.sh` failing to find Java for the production build step when run
  in an interactive shell that never sourced SDKMAN.
- Bookshelf provider missing from the Quick Book Match provider dropdown
  (a separate hardcoded list from the ones touched when the provider was
  first added).
- **OPDS/Komga "403 Forbidden" despite correct credentials** — root cause
  was the `opds_server_enabled` app setting being `false` in the database
  on both the dev and production instances (on production, the admin's own
  attempt to toggle it on via Settings had itself silently failed with
  403 — worth revisiting: check whether the production admin account
  actually has the `MANAGE_GLOBAL_PREFERENCES`/admin permission needed to
  save settings). Also found and fixed along the way: `AppSettings` is
  cached in-memory per JVM instance and only invalidated through the
  app's own settings-update path — a direct SQL `UPDATE` to fix the value
  on production didn't take effect until `booklore-api` was restarted.

### Changed
- Rebranded the in-app "Support BookLore" links (GitHub star → this fork,
  Ko-fi instead of the original's donation links) and added a fork notice
  to the README, since the upstream project appears to have been
  abandoned by its maintainer.
- OPDS/Komga Basic Auth security chains now wire an explicit
  `DaoAuthenticationProvider` per chain instead of relying on a single
  shared `AuthenticationManager` bean — more robust with multiple
  `SecurityFilterChain` beans in play, even though it turned out not to
  be the cause of the 403 above.

### Planned
- **iOS companion app** — see [`docs/ios-app-plan.md`](docs/ios-app-plan.md).
  Scoped out 2026-08-02, on hold until the user is back from a trip.
