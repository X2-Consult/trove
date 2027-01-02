# Changelog

Curated, human-readable record of notable changes in this fork, distinct from
the git commit history (which is the authoritative record of *exactly* what
changed, line by line — see `git log`). This file tracks the *why* and the
bigger picture, updated as we go.

## v1.1.1 — 2027-01-02 — Patched build tools and an updated website

A small release. Nothing changes in how Trove works, and there are no database changes, so upgrading is
the usual deploy.

### Security
- **Patched packages in the web app's build tools.** npm reported 39 vulnerable packages, the ones behind
  the repository's Dependabot alerts: tar, glob, minimatch, semver, js-yaml, and beasties with the HTML
  and CSS parsers it uses. They're in the tools that build, test and lint the web app; only js-yaml was a
  production dependency, and none of them end up in the browser. All are on patched versions now, and
  npm audit reports none.

### Changed
- **The website and README describe v1.1.0:** big libraries, the extra metadata sources and the
  Metadata Score. "Full-text search" was reworded: the library search covers titles, authors, series
  and ISBNs, and the reader searches inside a book.
- The website can now be verified in Google Search Console.

## v1.1.0 — 2027-01-02 — The library a page at a time

The web app no longer downloads the whole library to show one screen of it,
the server needs a fraction of the memory it did for a large library, and the
November sign-in fixes get their follow-ups.

### Before you upgrade
- **Back up your database.** A database migration (V20) runs by itself on
  the first start. It adds a sort name for authors, a natural-sort collation
  and a search index. If Postgres can't create the collation (no ICU) or the
  `pg_trgm` extension, that part is skipped. Everything still works, with
  plainer sorting or slower search.
- **Remote (forward-auth) login now trusts only the same machine by
  default.** If your proxy runs in another container or on another machine,
  set `REMOTE_AUTH_TRUSTED_PROXIES` to its address (IP addresses or CIDR
  ranges, no hostnames). Otherwise remote logins are refused, and the log
  says which address to add. See
  [Forward auth with a proxy](https://github.com/X2-Consult/trove/blob/master/docs/forward-auth-with-proxy.md).
- **OIDC:** some accounts re-link only when their email in Trove matches an
  email the provider has verified. That covers accounts OIDC created before
  subjects were stored, and accounts tied to a provider that's no longer
  configured.

### Added
- **The library loads a page at a time.** These screens now fetch only what
  they show from the server:
  - the book browser;
  - series and authors;
  - the metadata manager and bulk actions;
  - Library Stats and Reading Stats.

  Filters, search, sorting and series collapse all run on the server.
  "Select all" selects every matching book across pages. Page sizes are 100,
  250, 500 or 1,000 (default 100), shown as continuous scroll or numbered
  pages. Only the cards near the screen are drawn, so a page of 1,000 opens
  about as fast as one of 100. An admin can go back to the old full list
  under **Settings → Global Preferences → Load the Library a Page at a
  Time**.
- **Find the books whose metadata needs work.** On Library Stats, click a
  band of the Metadata Score chart, or its name in the legend, to open the
  books in it. A new **Metadata Score** sort puts the weakest metadata
  first. Add it to your sort menu under **Settings → View Preferences →
  Visible Sort Fields**.
- Filter lists can be searched, published year filters as a range, and the
  file size filter gains 100–250 MB and 2–5 GB.

### Changed
- **Far less server memory for a large library.** The full book list and
  the stats list are sent a batch at a time, and the Komga API reads a page
  at a time. Before, the whole library was held in memory at once. In a test
  with 58,630 books, peak memory fell from about 4.2 GB to 1.2 GB, and the
  load ran within a 512 MB heap. If you gave Java a large heap for a big
  library, you may be able to lower it.
- Book lists load comic metadata in one lookup, not one query per book.
- Metadata Score bands on Library Stats now run up to, but not including,
  the next band. Before, a fractional score such as 69.5 fell between two
  bands and wasn't counted. The bands now match the book browser's match
  score filter, so the Poor/Very Poor split moves from 25 to 30.
- The metadata manager's button, page and actions all need **Access Bulk
  Metadata Editor** (or admin). Before, the button, the page and its merges
  and deletes each checked a different permission.

### Fixed
- **Magic shelves** over OPDS and Kobo, and in the paged library:
  - File type and file size rules work. They were dropped, so the shelf
    showed the whole library.
  - Rules on empty values and shelves no longer fail on Postgres.
  - Another user's reading progress no longer hides a book.
  - "Fully read" needs every book in the series read.
  - A rule that can't be applied matches nothing instead of everything.
- Opening a permission-checked page directly, reloading it, or opening it
  in a new tab no longer sends you to the dashboard. This covers the
  metadata manager, the stats pages, Bookdrop and library management.
- **Book files:** these showed nothing, or sorted and filtered as if every
  book were empty:
  - Library Stats' Library Size (it showed 0 KB);
  - the table view's File Size column;
  - the file name, path and size sorts;
  - the file size filter;
  - the reader's file details;
  - the file mover's preview.

  They now read the book's files. Library Size adds up each book's main
  file.
- Komga API: an admin's series list for a single library came back empty on
  Postgres.

### Security
Follow-ups to the sign-in fixes of 2026-11-30, which CHANGELOG.md describes
in full:
- **Two more ways to take over an account through OIDC are closed.** A
  verified email now only vouches for the exact address it came with, so an
  admin-mapped claim such as `mail` isn't taken as verified. A matching
  subject now has to come from the configured provider.
- **Remote login no longer trusts every private network** (see *Before you
  upgrade*). On Docker, those ranges include the bridge gateway, which is
  where connections through a published port arrive from.
- **Login rate limits can't be bypassed any more:**
  - Parallel guesses can't slip through: each attempt is counted before the
    password is checked.
  - The owner's own sign-ins no longer reset the count for other people's
    guesses.
  - A device stuck on an old password counts once, so it no longer blocks
    everyone behind the same router.
  - Huge usernames can't fill memory.
  - Refused attempts are now saved to the audit log.
- **The web app keeps its access token to Trove.** After a 401 from any
  other site it used to retry the request with the token attached.
- **API tokens can't read the server logs or browse the file system.**
- **Sign-outs that weren't meant to happen:**
  - Two tabs refreshing at once no longer sign you out.
  - An admin resetting their own password stays signed in.
  - A shorter OIDC session duration now holds across refreshes.
- Open WebSocket connections close when the password changes.
- Password checks take the same time for accounts OIDC or remote auth
  created, so timing no longer reveals them.
- The audit log's GeoIP cache has a size limit.

### For developers
- **New server APIs**, following Grimmory's browse API:
  - `GET /api/v1/books/page`, `/books/facets`, `/books/ids`,
    `/books/counts` and `/books/stats-list`;
  - `GET /api/v1/series/page` and `/series/books`;
  - `GET /api/v1/authors/stats`;
  - `POST /api/v1/books/existing-isbns`;
  - the metadata manager's `values` and `book-count`.
- CI starts each image on an empty database before pushing it. The image
  must answer its health check with the right version, serve the web app
  and run as user 1000.
- Release notes now come from this changelog: the pipeline publishes the
  section headed with the release's tag.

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
