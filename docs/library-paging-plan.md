# Library paging plan

**Status:** approved 28 December 2026 (see [Decisions](#decisions)). Stage 1 is built: the server side
(paging, filters, sorts, search, sidebar counts, the admin switch and migration V20) and the web app side
(see [Stage 1 in the web app](#stage-1-in-the-web-app)). Stages 2, 3 and 4 are built (see
[Stage 2 as built](#stage-2-as-built), [Stage 3 as built](#stage-3-as-built) and
[Stage 4 as built](#stage-4-as-built)). With the admin switch on, no screen loads the full list.

The web app loads every book in the library in one request, then filters, sorts, searches and counts in
the browser. This plan moves that work to the server, so the web app only ever loads the page of books
it's showing. It follows the design Grimmory already shipped, adapted to Trove's screens.

## Why

Measured on the dev server with 4,510 books, after the comic metadata fix in `80f50260`:

| | Time per load |
|---|---|
| `GET /api/v1/books` (the whole library) | about 1.9 s (it was 3.9 s before `80f50260`) |
| Database part | about 0.5 s: one query returning 4,510 rows of about 150 columns |
| Backend part | about 1.35 s: building the books and writing about 4 MB of JSON |

The cost grows in step with the library: about 10 s at 25,000 books and about 40 s at 100,000, before the
browser has to hold and filter all of it. Paging makes each request cost the same however big the
library is. Estimated from the per-book costs above, a 100-book page takes about 60 ms and a 1,000-book
page about 0.4 s. These are estimates, to be measured.

**Goal:** a page of books, the sidebar counts and the dashboard all load in well under a second at
100,000 books, and the web app never downloads the whole library.

## What uses the whole list today

71 web app files read the full list (`bookState`, kept by `BookService`). It loads the first time
anything asks for it, and the sidebar asks for it as soon as the app opens.

| Area | Files | What it uses the full list for |
|---|---|---|
| Book browser (`features/book`) | 23 | Library, shelf, magic shelf, all books and unshelved views; the filter sidebar and its counts; sorting; search within a view; series collapse; selection; table view; the global search box in the top bar |
| Sidebar menu (`shared/layout`) | 1 | Book counts for all books, each library, shelf and magic shelf, unshelved books, and the number of series |
| Dashboard | 1 | Last read, last listened, recently added, random and magic shelf rows |
| Magic shelves | 3 | Evaluating shelf rules in the browser (`book-rule-evaluator.service.ts`) for views and counts |
| Series browser and series page | 3 | Grouping books into series |
| Author browser | 2 | Books per author |
| Metadata manager and bulk actions | 9 | Looking up selected books, bulk edits |
| Stats | 24 | Every chart is computed from the full list |
| Other | 5 | File mover, content restrictions editor (lists of categories and tags), comic reader (next book in series), URL helper |

(The notebook screen matched the search, but it loads its own data.)

## What Trove already has

- **Magic shelf rules on the server.** `BookRuleEvaluatorService.toSpecification` turns a shelf's rules
  into a database query; OPDS and Kobo already use it. It supports every rule field the web app has,
  plus `genre`. What still needs checking is that each operator gives the same answers as the web app
  (case, dates, empty values).
- **Stored search text.** `book_metadata.search_text` holds title, subtitle, series and authors,
  lowercased and accent-stripped, and is updated whenever metadata is saved. OPDS search uses it.
- **Batch lookup by ID.** `GET /api/v1/books/batch?ids=…` returns books by ID.
- **Specification queries.** `BookRepository` already accepts JPA Specifications.
- **A pager in the web app.** View preferences already offer "scroll" or numbered "pages" (page sizes
  24, 48, 96 and 192, default 48), with a pager component (`shared/components/book-pager`). Today it
  pages through the full list in the browser.
- **Batched comic metadata** for book lists (`BookQueryService`, `80f50260`), and a test that counts
  the SQL statements a list load runs (`BookListQueryCountDataJpaTest`).

## Grimmory's design (reference)

Grimmory split from the same codebase and has replaced its whole-library list. Its backend browse code
is about 3,350 lines across 39 files (`backend/.../browse` and `service/browse`).

- **`GET /api/v1/books/page`** with:
  - `sort`: comma-separated keys, `-` for descending, for example `seriesName,-seriesNumber`.
  - `facet`: repeatable `key:value`. `+` requires a value and `-` excludes one, for example
    `facet=genre:Mystery&facet=-tag:Space`.
  - `facet_logic` for the unprefixed values, `query` for free-text search, and `collapse_series`.
  - `page`/`size`, or the opaque `cursor` from the previous response.
- **Response:** `{content, page: {number, size, totalElements, totalPages, cursor}, links}`.
- **Two-step fetch:** the first query returns only the page's book IDs and the total, which is cheap with
  any filter or sort. The second loads those books in full by ID. Paging a query that also fetches
  collections would make Hibernate load every row and page in memory.
- **The cursor** pins the sort, the filters and the random-sort seed, so pages stay consistent while you
  move between them. Paging inside it is by offset.
- **Views as facets:** a library, shelf or magic shelf is just another facet value (magic shelves
  appear as `magic:<id>` values of the shelf facet).
- **`GET /api/v1/books/facets`** lists the filters available for the current view. **`GET
  /api/v1/books/facets/{name}`** returns one filter's values and counts, with search and paging for
  long lists such as authors. Facet results are cached for 30 seconds.
- **Search** uses `LIKE` over title, subtitle, series, ISBNs, ASIN, authors, categories and tags.
- **Access:** library access and content restrictions are applied as part of the query
  (`BrowseScope`, `ContentRestrictionSpecification`), not afterwards in Java.
- **Page size** is capped at 100.

Their web app was rebuilt around this API (about 60 files). It has diverged from Trove's, so we'd adapt
Trove's own screens rather than copy theirs.

## Build approach

**Server: port Grimmory's browse code, with its tests, then adapt it.** It's safer than writing new code:

- **It fits Trove closely.** The two codebases share a history, and a check of Grimmory's 39 browse
  files found:
  - Only 3 use classes Trove lacks: their response types (`FacetGroupsResponse` and its parts) and
    `ContentRestrictionSpecification`, which turns content restrictions into a query condition.
  - Their queries name 49 entity fields as strings, and all 49 exist on Trove's entities. These names
    are only checked when the code runs, so the port still needs the tests to run.
- **Its tests come too:** 15 test files, about 3,000 lines. Code written from scratch would have to
  rediscover cases Grimmory has already fixed, for example:
  - counting a filter's values without applying that filter's own selection;
  - keeping random order stable from page to page;
  - Hibernate loading every row when a paged query also fetches each book's files.
- **Later Grimmory fixes stay easy to port.** Both projects are AGPL-3.0. Ported commits credit
  Grimmory, as earlier ports did.

**Web app: Trove's own code.** Grimmory's screens were redesigned around their API and no longer match
Trove's. Trove already has the pager, the scrolling list and the selection handling, so those get
connected to the new endpoints.

**Today's web app behaviour is the spec.** The ported server code has to give the same results as
Trove's browser-side filtering does now. Known differences to change during the port:

- Grimmory's search isn't accent-insensitive. Trove's is, and keeps the 2-character minimum.
- Page size goes up to 1,000, not 100.
- Their rating, match score and other bands may not match Trove's filter ranges. Trove's ranges win.
- Trove-only sorts and filters get added: for example Smashwords rating, author surname and "all
  metadata locked".

The checks in [Making sure results match](#making-sure-results-match) catch anything else before a stage
ships.

## Proposed server API

All new endpoints sit next to the existing ones. `GET /api/v1/books` stays as it is, for API users
and for screens not yet moved.

| Endpoint | Returns |
|---|---|
| `GET /api/v1/books/page` | One page of books for a view, with filters, sort and search (parameters as in Grimmory) |
| `GET /api/v1/books/ids` | Every matching book ID, in order, for "select all" (Grimmory's path) |
| `GET /api/v1/books/facets` and `/facets/{name}` | Filter values and counts for the sidebar |
| `GET /api/v1/books/counts` | Sidebar counts: all books, unshelved, each library, shelf and magic shelf, and the number of series |
| `GET /api/v1/series/page` | Stage 2: a page of the series browser, with each series' figures and the books its card shows |
| `GET /api/v1/series/books?name=` | Stage 2: every book with a series name, for the series page |
| `GET /api/v1/authors/stats` | Stage 2: the author browser's figures for each author name |
| `POST /api/v1/books/existing-isbns` | Stage 2: which of a list of ISBNs a library already has, for the bulk ISBN import |
| `GET /api/v1/books/metadata/manage/values` | Stage 3: the metadata manager's values of each kind, as written, with their book counts |
| `POST /api/v1/books/metadata/manage/book-count` | Stage 3: how many books have any of the given values, for a merge or delete |
| `GET /api/v1/books/stats-list` | Stage 4: every book the user can see, with only the fields the stats charts read |

Details:

- **Views** map to facets: `library:<id>`, `shelf:<id>`, `shelf:magic:<id>`,
  `shelf_status:unshelved`, and none for all books.
- **Page size:** any value from 1 to 1,000. The web app setting offers 100, 250, 500 and 1,000, and
  replaces today's 24–192 options.
- **Filters:** all 25 of the sidebar's filter types today. The AND/OR choice applies within one filter;
  different filters always combine with AND (see Decisions):
  - author, category, series, publisher, tag, mood, language, narrator
  - read status, personal rating, shelf, shelf status, match score
  - published date, file size, page count
  - Amazon, Goodreads and Hardcover ratings
  - age rating, content rating
  - comic characters, teams, locations and creators

  Grimmory has nearly all of these; its facet registry is the starting point.
- **Sorts:** Trove's 30 sort fields and multi-field sorting. Most map to a column. A few need a
  database expression or a decision:
  - author by surname
  - "all metadata locked", which is worked out in Java today from 49 lock flags
  - file name, file path and book type
  - reading progress, which is per user
  - random, which uses a seed so pages don't repeat
- **Search** stays accent-insensitive and needs at least 2 characters, as it does in the browser today.
  - Title, subtitle, series and authors are matched through `search_text`, which already holds them
    without accents. Genres, ISBNs, the ASIN and file names each get their own condition, so
    `search_text` and its rebuild stay as they are.
  - Each condition is a separate subquery that Postgres runs once, not once per book.
  - A `pg_trgm` trigram index on `search_text` (migration V20) keeps `LIKE '%term%'` fast at large
    sizes. `pg_trgm` is a trusted extension, so the database owner can create it; if it can't be
    created, search still works without the index.
- **Series collapse:** one card per series, as in Grimmory's `BookSeriesCollapsePageFetcher`.
- **Per-user data on each page:**
  - reading progress (two queries per page, as now)
  - only the user's own shelves
  - library access and content restrictions inside the query. Trove's
    `ContentRestrictionService.applyRestrictions` filters loaded books in Java, so it needs a
    Specification version like Grimmory's.
- **Query count:** each page loads with a fixed number of SQL statements, checked by a test like
  `BookListQueryCountDataJpaTest`.

## Web app changes, by stage

Each stage ships on its own, with the rest of the app still on the full list until its stage. Once a
stage is out, the full list loads only when someone opens a screen that still needs it.

**Stage 1: the startup path.** After this, opening the app and browsing the library never loads the
full list.

- Book browser: every view, the filter sidebar, sorting, search within a view, series collapse and
  the table view use `/books/page` and `/books/facets`.
- Filter sidebar: "Or" applies within one filter only; a search box for filters with more than 100
  values; published year as a from–to range.
- Page size setting from 100 to 1,000. In "pages" mode, numbered pages. In "scroll" mode, the next
  page loads as you near the end.
- "Select all" selects every book matching the current view and filters, using `/books/ids`.
  Bulk actions keep working on IDs; where they need full books, they use `/books/batch`.
- Sidebar counts from `/books/counts`.
- Dashboard rows from `/books/page` with a sort and a small size; magic shelf rows use the shelf's
  facet.
- Global search box from `/books/page?query=…&size=50`, the 50 results it shows today.
- Live updates over the WebSocket:
  - an updated book that's on the current page is patched in place;
  - when books are added or removed, the counts and the current page refresh a moment later, or a
    notice appears if you have books selected.

### Stage 1 in the web app

How the built version behaves, beyond the list above:

- **The switch:** Settings > Application > Search > "Load the Library a Page at a Time", on by default.
  Turned off, the web app loads the whole library as before. The change applies when each person next
  loads the page.
- **Links keep working:** view, filter, sort and page addresses keep their current format, so saved
  links and bookmarks open the same books. Filter values map to the server's facet values in
  `browse-request.ts`.
- **Page sizes:** a saved page size from the old list (24 to 192) becomes 100.
- **Large pages:** pages mode used to put every card of the page on screen at once, which was fine up
  to 192 but not at 1,000: on dev, a headless browser took 30 seconds to show a page of 500 and 97
  seconds for 1,000, whether the books came from the server or the full list. Pages mode now uses
  the same virtual scroller as scroll mode, inside the same scrolling area with the pager below, so only
  the cards near the screen exist. Pages of 100, 500 and 1,000 all open in about 3 seconds there. The
  space between rows is each card's margin rather than the grid's gap, since the scroller measures a
  row as a card with its margins.
- **Books loaded so far:** the books on the pages someone has looked at are kept in the web app's book
  list, marked as not the whole library, so the book page, reader and dialogs find them without a
  request. A screen from a later stage (series, authors, stats, metadata manager) still loads the full
  list when it's opened, and only then.
- **Selected books not on the page:** bulk actions that need full books fetch them with
  `/books/batch`, 500 at a time.
- **Live updates:** a changed book on the page is patched in place. When books are added or removed,
  the page and the sidebar counts refresh 1.5 seconds later. With books selected, a notice appears and
  the page refreshes once the selection is cleared.

**Checked on the copy of dev** (4,510 books), in a headless browser against the worktree:

- No screen in Stage 1 requested the full list: the dashboard, every view, both paging modes, the
  page sizes, filters (sidebar, links and the year range), search, random order, series collapse,
  select all and the global search.
- The sidebar counts equalled `/books/counts`, and "Select all" selected all 4,510 books.
- A book from `/books/page` has every field the full list sends, so the dashboard's progress rows
  work unchanged.
- The magic shelf comparison gave the same books as before for all 69 test rules.
- In pages mode at 500 a page: a 7-column grid with no overlaps; scrolling reaches the page's last book,
  with the pager below it; the next page starts at the top; a book selected at the bottom stays
  selected after scrolling away; and selecting a collapsed series selects all of its books. The same
  with the full list.

That check found one server bug, now fixed: a magic shelf failed on Postgres whenever the list was
sorted by anything but ID, because its rules use `DISTINCT`, which Postgres won't combine with an
`ORDER BY` on columns the query doesn't select. In the browse API, the rules now run as a subquery
of matching IDs instead.

**Stage 2: series, authors and the smaller screens.**

- Series browser and series page, using series facets or a series endpoint.
- Author browser.
- Comic reader's next-in-series lookup.
- Content restrictions editor's value lists, from facet values.
- File mover and URL helper, using `/books/batch`.

### Stage 2 as built

All four endpoints work over the books the user can see (their libraries, less content restrictions),
as the rest of the browse API does, and give the figures the web app used to work out from the full
list. With the admin switch off, every screen below works from the full list as before.

- **Series browser:** pages of 60 series from `/series/page`, searched, filtered and sorted on the
  server, with the next page loading as the grid nears the end. Each page brings the books its cards
  show (up to 7 covers and the next unread book), which are kept like the book list's books, so
  "Read next" finds them. The sidebar's series count is the same number.
- **Series page:** the books with the page's series name come from `/series/books`; the page then
  groups them as it always has. Links to a series from a book (its card, the table and the book page)
  pass the book (`?book=<id>`) when the whole library isn't loaded, because some of a series' books
  can't say which of two same-name series it is; the page shows the series that book is in.
- **Books in a series:** the book page's series list and the comic reader's next and previous book
  use `/series/books` too.
- **Author browser:** its figures (libraries, genres, books read and being read, series, last added
  and last read, ratings) come from `/authors/stats`, in one request.
- **Author page:** the author's books come from the browse API's author filter, 1,000 at a time.
- **Book page:** loads its own book from the server if it isn't loaded, instead of waiting for the
  whole library. The metadata editor and picker suggest authors, genres, moods, tags, publishers and
  series from the server as you type, as the bulk metadata editor does since Stage 1.
- **Reading a book** that isn't loaded fetches it first.
- **Value lists:** the content restrictions editor, the magic shelf editor's genres and the add
  physical book dialog's authors and genres come from facets. The facet endpoint gives 100 values a
  request, so a list of about 1,100 genres takes 12 requests, about half a second, when the dialog
  opens.
- **File mover:** fetches selected books that aren't loaded with `/books/batch`.
- **File attacher:** searches the library on the server for the book to attach to.
- **Bulk ISBN import:** asks the server which ISBNs the library already has. Before, it checked the
  books the browser had loaded, which with paging could be only a page of them, so duplicates got
  through.
- **Book state:** a book the server sends again unchanged no longer counts as a change. Before, the book
  page and the series list it loads kept reloading each other.

**Checked on the copy of dev** (4,510 books, 922 series, 748 author names):

- Series: all 922 series have the same key, name, authors, counts, status, next unread book, covers,
  and last read and added dates as the web app's own code works out. Every status filter, sort and
  search gives the same series. The name sorts differ only where names contain numbers (see below).
- Series page: the same books for 153 series names; same-name series open on the right one by book.
- Authors: all 748 author names have the same figures; the author page shows the same books for 131
  authors.
- Existing ISBNs: the same as the old check for 900 ISBNs.
- In a headless browser, no Stage 2 screen requested the full list: the series browser (scrolled to
  the end, filtered, sorted and searched), series pages, "Read next", the author browser and page,
  the book page, the magic shelf editor, the add physical book and bulk ISBN dialogs, the file mover,
  the file attacher and the content restrictions editor. The comic reader's next and previous book
  wasn't checked in a browser, because the dev library has no comics; it uses the same lookup as the
  book page's series list.
- Timings: `/series/page` takes about 0.4 to 0.9 seconds for 500 series and their 1,200 card books;
  the browser asks for 60 at a time. `/authors/stats` takes about 0.1 seconds.

The check found two server bugs, both fixed: author figures failed for any book the user had no
reading progress on, and the author page couldn't load an author with an empty name.

**Stage 3: metadata manager and bulk actions.** These look up selected books from the full list; they
move to IDs plus `/books/batch`, and "apply to everything matching a filter" for very large
selections.

### Stage 3 as built

With the admin switch off, these work from the full list as before.

- **Metadata manager:** its seven lists (authors, genres, moods, tags, series, publishers and
  languages) come from `/metadata/manage/values` in one request, over the books the user can see.
  Unlike the sidebar's filter values, spellings that differ only in case stay apart, since the
  manager is where they're found and merged (on dev, 69 genre names and 4 author names are the same
  as another apart from case). When a merge or delete dialog for several values opens, the number
  of books it changes comes from `/metadata/manage/book-count`, each book counted once.
- **After a merge or delete,** and after a library's settings change, the web app used to download
  the whole library again. Paged, it fetches again only the books it holds, through `/books/batch`;
  pages showing them update in place, and pages and counts that a book leaving changes load again.
- **Bulk metadata edit and metadata refresh dialogs:** the number selected comes from the selection,
  and the list of titles shows the first 100, fetching any that aren't loaded, then "and N more".
  Before, selecting every book loaded every book just to list their titles. The edit and the refresh
  themselves go by ID, as they did.
- **Metadata review dialog** (reviewing fetched metadata) fetches the books it reviews that aren't
  loaded.
- **Cover search** fetches its book if it isn't loaded, to fill in the title and author.

The plan also had "apply to everything matching a filter" for very large selections. It isn't
needed: every bulk action already sends book IDs, and the IDs of every book in a 50,000-book library
are about 300 KB. Only the dialogs that listed every selected book needed changing. The multi-book
metadata editor and the file mover still fetch every selected book, because they show and change
each one.

**Checked on the copy of dev:**

- All seven lists have the same values and counts as the manager's own code over the full list
  (748 authors, 1,158 genres, 3 moods, 4 tags, 916 series, 440 publishers, 11 languages). They load
  in about half a second (128 KB), against 4.8 MB for the full list.
- Book counts for 175 random selections of 2 to 30 values, and for "select all" on each list, match
  the number of distinct books the old code counted.
- In a headless browser, none of these requested the full list: the metadata manager and its merge
  and delete dialogs, a reload after a change, the bulk edit and refresh dialogs with all 4,510
  books selected (one batch request each), the review dialog and cover search for books that weren't
  loaded. With the switch off, the manager shows the same lists and counts as before.

### Stage 4 as built

The plan had the charts moving to totals worked out on the server. Instead, the stats pages get a
smaller book list and the charts keep their own code, so they give the same results as before (see
[Decisions](#decisions)). With the admin switch off, they work from the full list as before.

- **`/books/stats-list`** sends every book the user can see, each with only what the charts read:
  - the main file's format, the library, the date added and the metadata match score;
  - the user's read status, rating, date finished and reading progress (percentages only);
  - title, authors, genres, moods, tags, series name and number, publisher, published date, page
    count, language and ratings.
- **Same values as the full list:** the same books, the same rule for the main file, and the user's
  progress added by the same code. The full list leaves out the series total and the Lubimyczytac
  rating, which two charts read, so this list leaves them out too.
- **The stats pages** (Library Stats and Reading Stats) load it once each time they open, and their
  charts share it. It isn't kept in the app's book list. In all, 22 charts read it, plus the services
  behind the Library Stats summary and its library picker. The other Reading Stats charts already had
  their own endpoints.

**Checked on the copy of dev:**

- For all 4,510 books, every field the charts read matches the full list. Genres come in a different
  order on 67 books. The full list's own genre order also changes between requests (76 books between
  two in a row), so this is not new. The only chart where genre order shows is the author chart's
  tooltip, which lists an author's first three genres.
- The list is 2.3 MB (310 KB compressed), against 4.8 MB (656 KB) for the full list. It loads in 1.3
  seconds, against 2.1.
- In a headless browser, with the switch on and then off, all 32 charts on the two pages had the
  same data. The summary figures matched too. On Library Stats this held for both libraries and for
  each of the top-items chart's six kinds.
- With the switch on, neither stats page requested the full list; each made one stats list request.
  Opening every other screen (dashboard, book browser views, series, authors, book page, metadata
  manager, bookdrop, notebook and settings) didn't request it either.
- Not fixed: "Library Size" on Library Stats shows 0 KB, with the switch on or off. It adds up a
  file size that the book list has never sent. Fixing it changes the figure, so it's a separate
  change.

With all four stages built, no screen loads the full list. The endpoint stays for API users and for
the admin switch.

## Performance and scale testing

- **Offset paging** is fine to 100,000 books for normal browsing; deep pages cost a little more. Keyset
  paging can come later if deep pages turn out slow.
- **Indexes:** the trigram index on `search_text`, and indexes for the common sorts (title, added
  date, series). Each one gets checked with `EXPLAIN` before it's added.
- **A 100,000-book test database:** a separate database on dev, filled by copying the dev library's
  rows with new IDs, to measure page, facet and count times at that size. Dev's own database and
  library are left alone.
- **Migrations:** H2 tests don't run Flyway SQL, so each migration is also checked on Postgres.
- Before and after timings for each stage, measured the same way as for `80f50260`.

## Making sure results match

The risk in this change is the server answering differently from the browser.

- **Magic shelves:** for every magic shelf on dev, and on prod via a read-only check you'd run, compare
  the server's book IDs with the web app's evaluator on the same books. Any difference gets fixed before
  Stage 1 ships.
- **Filters, sorts and search:** for each filter type and sort field, compare the new endpoint's
  results and order with the current in-browser logic, on the dev library.
- **Tests:** server tests for each filter, sort and search rule. Web tests for the pager, selection and
  live-update behaviour.

Found after Stage 4 (30 December 2026): with the usual "and" logic, choosing two values of a filter
where a book has only one value (two match score bands, two read statuses, two page count ranges)
found no books when paged. The web app's own filters find books with either. The server now does the
same for those filters: language, narrator, content and age rating, page count, match score, published
year, shelf status, read status, personal rating, file size and the external ratings. A filter of
names a book can have several of, such as genres, still finds books with all of them.

## Where the server differs from today's web app

Found while matching the port to the web app's code. Each is deliberate; most fix something that
doesn't work today.

**Sorts**

- Books with no value sort last in both directions. Today they come first when sorting in descending
  order, for example unrated books ahead of the best rated.
- File name, file path and file size sorts work. Today they read fields the book list never sends, so
  they leave the order unchanged.
- The "Locked" sort works. Today it compares true/false values, which the sorter treats as equal.
  Also, the "all metadata locked" flag counted four locks Trove doesn't store (three Douban, one
  external URL), so it was never true; it now counts the 49 that exist.
- Random order stays the same from page to page (a seed in the cursor). Today it reshuffles on every
  sort.
- Author sorts use the first author. Today two books with the same first author are ordered by the
  second.
- "Author (surname)" is stored as `author.sort_name`, set on every save, with the same rule as today:
  the last word first.
- Natural order ("Part 2" before "Part 10") uses an ICU collation that V20 creates. A Postgres built
  without ICU falls back to its own order.
- Book type, file name, file size and file path use the book's first book-format file. For a book with
  more than one format, the web app uses the library's format priority instead.
- Reading progress uses the furthest progress across formats. Today it uses the first format that has
  any.
- Where punctuation comes before a number, as in "Name (5)" and "Name 4", the collation can order the
  two differently from the web app, which splits text and numbers itself. On the dev library this
  changed 10 title pairs and 1 publisher pair.

**Filters**

- The file size filter works. Today it reads the same missing field as the file size sort, so it shows
  no values. Its ranges also gain 100–250 MB and 2–5 GB, which today's list skips.
- "No file" includes a book whose only file is a supplementary one.
- In "Or" mode, the choice applies within one filter only: two genres find books with either, but a
  genre and a read status still find books with both. Today "Or" mode joins different filters with OR
  too, so a genre and a read status find books with either.
- Values that differ only in case, such as "Romance" and "romance" or "en" and "EN", are one value in
  the sidebar, shown in the spelling most of its books have. Its count is the number of books it finds,
  since the filter has always ignored case. Today they're listed separately, each with its own count.
- Each filter lists its 100 most common values, with a search for the rest. Today it lists every value.
- Published year is a range (from, to) rather than a list of years.

**Book browser**

- Series collapse groups books by series name. Today the web app also splits a series name shared by
  different authors into one card per author.
- The sidebar's counts include the search, so each count is what clicking that value would show.
  Today they ignore the search.

**Metadata manager**

- Values with the same book count are in alphabetical order. Before, they came in the order the
  library listed their books.

**Series browser**

- Series names sort the way the book list sorts them: numbers by value, so "Part 2" comes before
  "Part 10". Today the series browser sorts them as text. On the copy of dev that changes the order of
  2 pairs of neighbouring series out of 922.
- Series that tie on the chosen sort (the same book count, say) come in name order. Today they keep
  the order they were found in.

**Magic shelves**

The server evaluates magic shelf rules for the paged list, the sidebar counts and OPDS. The
comparison on dev found and fixed several server bugs (file type and file size rules were ignored, so
those shelves showed every book; empty number and date rules failed on Postgres; another user's
reading progress could hide a book; "fully read" included series only partly read). Where the server
still differs from today's web app:

- File type and file size rules work. Today they read fields the book list never sends, so they match
  nothing. File type matches any of the book's formats, like the sidebar filter; file size uses the
  book's first book-format file, like the sidebar filter and sort.
- Series "completed" and "ongoing" and the "missing latest" gap rule work. They need each series'
  total, which the book list doesn't send either, so today they match nothing.
- Description rules work. The book list doesn't send descriptions, so today they match nothing.
- Text rules compare text. Today a title that can be read as a date, such as one ending in a number,
  is treated as a date, so "title contains" misses it.
- A shelf whose rules the database can't run shows no books and logs a warning, so it can't stop the
  sidebar or the list from loading.

**Search**

- The search also matches the subtitle and the ASIN.
- A genre or file name with accents is found only by a search that includes the accents. Titles,
  series and authors ignore accents either way, as today.
- Apostrophes and semicolons count, so "dont" doesn't find "don't". The web app removes them before
  comparing.

## Decisions

Settled on 28 December 2026:

1. **Page sizes:** 100, 250, 500 and 1,000, replacing 24–192. The default is 100.
2. **Scroll mode:** both modes stay. Continuous scroll loads the next page as you near the end; numbered
   pages show the pager. Users keep their current choice.
3. **Select all:** selects every book matching the current view and filters, across all pages, using
   `/books/ids`.
4. **API shape:** Grimmory's parameter names and response format, as ported.
5. **Rollout:** the first prod release includes an admin setting to switch the web app back to the full
   list without a redeploy. It's removed once paging has proven itself.

Settled on 29 December 2026, after comparing the server with the web app on a copy of dev:

6. **Combining filters:** "Or" applies within one filter, and different filters always combine with
   AND. The web app's sidebar changes to match in Stage 1.
7. **Case:** values that differ only in case are counted as one, so a value's count always equals the
   books it finds.

Settled on 30 December 2026:

8. **Stats:** the stats pages get a book list with only the fields their charts read, and every chart
   keeps its own code, rather than each chart getting its figures from the server.

## Rough size

Stage 1 is the largest piece:
- **Server:** the browse core, filters, sorts, search, facets, counts and access scope, ported from
  Grimmory with its tests and adapted.
- **Web app:** the book browser, sidebar, dashboard and global search.

Stages 2 and 3 are each smaller, and Stage 4 is mostly many small chart changes. I'd ship and measure
each stage before starting the next.
