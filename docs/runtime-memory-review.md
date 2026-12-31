# Server memory review: fix the Java server, or rewrite it?

**Status:** review, 30 December 2026, measured on the dev box. Step 1 of the fixes was built on 31
December 2026 (see [Step 1 as built](#step-1-as-built)); not yet on prod.

**Recommendation:** keep the Java server and fix the few places that load the whole library at once.
At rest the server already uses about 430 MB with prod's settings. Its large spikes come from a
handful of requests whose memory grows with the size of the library. A rewrite in another language
would save roughly 300 MB at rest, but it would not remove those spikes unless those requests were
designed differently, which can be done in Java for a small fraction of the work.

## How it was measured

- The server jar ran as a second copy on the dev box, bound to 127.0.0.1, against copies of the dev
  database. Java's native memory tracking gave the breakdown at each point.
- Each run had the same load: the web app's startup requests, pages of 100 books with several sorts,
  filter values, the stats list, the series, author and metadata manager screens, the full list
  twice, then a burst of 8 pages of 1,000 books and 2 full lists at once.
- Two library sizes:
  - **4,510 books**, the dev library.
  - **58,630 books**, a copy with every book repeated 12 more times. It has 13 copies of each title
    and author, so it is a stand-in for a real 60,000-book library, not a perfect one.
- The dev box has 2 CPU cores shared with the running dev services, so timings are rough and
  comparable only to each other.
- Not measured: library scans and metadata batches. They read and write real library files, so they
  can't be run safely against the copy.

## What the server uses today

### 4,510 books

| JVM settings | Start | At rest | Peak under load | 45 s after the load |
|---|---|---|---|---|
| Java defaults (G1, heap up to 25% of RAM; how dev runs) | 30 s | 878 MB | 968 MB | 968 MB |
| Prod's settings (Grimmory's Shenandoah set, heap up to 60% of RAM) | 36 s | 520 MB | 1,249 MB | 432 MB |
| Prod's settings with the heap capped at 512 MB | 45 s | 441 MB | 842 MB | 427 MB |
| Serial GC, heap capped at 512 MB | 28 s | 599 MB | 833 MB | 829 MB |
| Prod's settings, 512 MB cap, with an AOT cache | 25.5 s | 412 MB | 809 MB | 464 MB |

The breakdown shows where the memory goes:

- **The books themselves are small.** After a full garbage collection the live data is about
  100 MB.
- **The JVM and the libraries cost about 330 MB whatever the library size.** That's class metadata
  for Spring, Hibernate and the other libraries (about 115 MB), compiled code (30 to 65 MB),
  class and symbol tables (about 60 MB), garbage collector structures and the rest. Threads cost only
  5 MB, because virtual threads are on.
- **The rest is heap the JVM keeps after a busy moment.** With Java's defaults it never gives it
  back. Prod's Shenandoah settings give it back within seconds, which is why prod settles at about
  430 MB.

So at this size prod's settings are already close to the floor. The remaining issue is the peak: with
the heap allowed 60% of RAM, one burst took 1.25 GB, and on prod's 15 GB box it could take more.

### 58,630 books

With prod's settings:

| Request | Time | Response | Peak memory |
|---|---|---|---|
| Browsing: counts, pages of 100, filter values | 0.7–2.8 s | 112 KB a page | 1,131 MB |
| 8 pages of 1,000 at once | 6.5–9.5 s | 1.1 MB each | 1,389 MB |
| Series, authors and metadata manager | 0.9–1.6 s | up to 0.5 MB | 910 MB |
| Stats list (the stats pages) | 12–18 s | 30.6 MB | 1,131 MB |
| **Full list** (`GET /api/v1/books`) | **17–18 s** | **64.6 MB** | **2,114 MB** |
| The full load's burst (2 full lists and 8 pages of 1,000) | 46 s | | **4,249 MB** |

With the heap capped at 1 GB, each request worked on its own, but the full list took 34 seconds, and
**two full lists at once crashed the server with an out-of-memory error**.

Memory came back to about 450 MB after every request. So the paged screens hold up at this size, and
what grows with the library is a few requests that build the whole library in memory:

- **`GET /api/v1/books`**, the full list. The web app no longer uses it with paging on, but API
  clients do, and so does the web app with the admin switch off.
- **`GET /api/v1/books/stats-list`**, which the stats pages load. At this size it's 30 MB for the
  browser to download and chart.
- **The Komga API** (comic reader apps): for users who aren't admins, each request loads every book
  with its metadata, then picks out a page.

The report of a 60,000-book library being unusable in Grimmory fits this. Its book browser is paged,
like Trove's, but any request of this kind takes many seconds and gigabytes at that size.

### Outside the server

- **Chromium**, for Amazon and Goodreads metadata pages: one headless browser with one page uses
  about 430 MB, plus Playwright's driver. It runs only during metadata lookups and closes after 5
  idle minutes. A rewrite would need it too, because it's what gets past their bot blocking.
- **The dev box only:** the web app's development server (`ng serve`) uses 1.9 GB plus 0.66 GB for
  its build helper, and each Gradle daemon about 0.75 GB. Prod runs neither.

## Fixing it in Java

In order of value:

1. **Stream the whole-library responses.** Write each book to the response as it's read from the
   database, in batches of about 1,000, instead of building the whole list first. Memory then stays
   flat whatever the library size, and the first bytes arrive sooner. This applies to the full list
   and the stats list. The Komga API should page in the database, as OPDS already does. (Built:
   see [Step 1 as built](#step-1-as-built).)
2. **Cap the heap on prod.** Replace `MaxRAMPercentage=60` with a fixed `-Xmx`, so one burst can't
   take several gigabytes of a box shared with Postgres and Bookshelf. With today's code, 768 MB is
   safe for prod's library size. After step 1, 512 MB should be enough for any size. Keep the
   Shenandoah settings: they're what hand memory back.
3. **For very large libraries, chart totals on the server.** The stats list is fine at 4,500 books
   (1.3 s), but at 60,000 it's 30 MB for the browser. This is the per-chart option set aside in Stage
   4 of the paging work; only needed if libraries that size matter.
4. **Optional: an AOT cache at deploy time.** It cuts start time by about 30% and idle memory by
   about 50 MB. It costs an extra step in `deploy.sh`: extract the jar, then a training run of about
   70 seconds.

Expected result: about 400–450 MB at rest, as today, and a peak bounded by the cap (about 800 MB in
total) instead of one that grows with the library.

Not recommended now:

- **Serial GC:** fast and simple, but it keeps its heap after a busy moment.
- **GraalVM native image:** it would cut the fixed 330 MB to perhaps 100–150 MB and start in about
  a second. But Spring, Hibernate, PDFBox, the image decoders, Playwright and the audio tag library
  all depend on reflection and resources that a native build has to be told about. That makes it a
  large and fragile change, and the build itself needs several gigabytes of RAM and a long time.

## Step 1 as built

Built 31 December 2026; not yet on prod.

- **The full list and the stats list are written a batch at a time.** A batch of books (500 for the
  full list, 2,000 for the stats list) is read, written to the response and let go of before the
  next, so the whole list is never in memory. The JSON is the same as before, book for book. This
  was checked against the old code at 4,510 books, for an admin and for a user with a content
  restriction, with and without descriptions. The books now come in ID order; before, the order
  wasn't fixed.
- **Shelf sizes are counted, not loaded.** Each book in the list carries its shelves, and each shelf
  its number of books. That number came from loading every book on the shelf. Batching made that
  happen once per batch, which at 58,630 books made the full list 2–3 times slower. It's now a count
  query when the shelf's books aren't already loaded. The paged views gain too: they loaded each
  shelf's books for every page.
- **The Komga API reads a page at a time** (`KomgaBookIndex`). Which books a user can see comes from
  the database, by the same rules as the paged views. Each book's series is worked out from a few
  columns, and only the books on the page are loaded whole. Before, every request from anyone but an
  admin loaded the whole library, and an admin's series list across libraries loaded it once for
  each series on the page.
- **Fixed along the way:** an admin's Komga series list for one library came back empty on Postgres.
  The query that fetched each series' books was one Postgres rejects. All 917 series of the dev
  library are now listed.

Results at 58,630 books, with the same load as above:

| Settings | Peak before | Peak after | Settled after |
|---|---|---|---|
| Prod's (heap up to 60% of RAM) | 4,249 MB | 1,235 MB | 442 MB |
| Heap capped at 512 MB | not run | 767 MB | 470 MB |

With a 1 GB cap, where the old code ran out of memory and stopped, an earlier build of this change
peaked at 1,173 MB.

The Komga API at 58,630 books, as the user with a restriction (old code capped at 1 GB, new at
512 MB):

| Request | Before | After |
|---|---|---|
| A page of 20 books | 14–23 s | 0.3–0.8 s |
| A page of 20 series | 13 s | 1.4 s |
| One series | 38 s | 0.7 s |
| One series' books | 42 s | 0.4 s |
| Peak memory | 1,348 MB | 479 MB |

Timings, measured old and new alternately while the dev box was busy with a metadata job:

- **Full list:** about as long as before (35–46 s against 30–46 s), but its first bytes arrive after
  about 1 s instead of 25–40 s.
- **Stats list:** about a quarter slower at 58,630 books (a median of about 19 s against 15 s), and
  faster at 4,510 (2.3 s against 5.6 s).

Trade-offs:

- A streamed list holds a database connection until it's fully sent, not just while it's read. The
  pool has 20 connections.
- If something fails partway through, the client gets a cut-off response instead of an error
  status. The web app treats both as a failed load.

Next is step 2, capping the heap on prod: with this change, 512 MB handled the whole load at 58,630
books.

## A rewrite

What another language would change:

- **Fixed cost:** a Go or Rust server typically rests at tens of megabytes, and Node or .NET at
  around 100 MB, against the JVM's 330 MB floor. These are typical figures for such servers, not
  measured here. The saving is roughly 300 MB at rest.
- **Spikes:** smaller per book, perhaps two to four times, because of lighter objects. But a request
  that builds a 65 MB response in memory still grows with the library in any language. Streaming is
  what fixes it, and that's a design choice, not a language feature.

What it would take:

- **Size:** about 100,000 lines of server code and 83,000 lines of tests (4,240 tests), covering
  400 endpoints. The web app's 69,000 lines could stay if the API stayed the same.
- **Formats and protocols:** working equivalents for PDF, EPUB, comic archives (RAR, 7z), audio tags,
  image formats such as WebP, TIFF and JPEG 2000, full-text search, headless Chromium, OIDC and
  WebSocket messaging. Also matching behaviour for Kobo sync, KOReader sync, OPDS and the Komga API,
  which devices depend on.
- **Data:** a migration from the current database, or a schema kept identical.
- **Upstream:** Grimmory's fixes and features could no longer be ported, since it stays Java.

That is many months of work with a long period of missing features, to save about 300 MB at rest.
[BookOrbit](https://github.com/bookorbit/bookorbit) shows the other path exists. It's a separate
NestJS (TypeScript) and Vue app on Postgres that can import from Booklore and Grimmory, and says it
stays fast with tens of thousands of books. It publishes no benchmarks or memory figures. If it is
fast at that size, it's most likely because of how it loads books, which is what the steps above do
for Trove.

## Prod figures that would help

The prod JVM settings live in the drop-in in `trove.service.d`. Whether its heap is capped at 25% or
60% of RAM isn't known here. These read-only commands on bookshelfserver would show it, along with
what the server uses there:

```
sudo cat /etc/systemd/system/trove.service.d/*.conf
systemctl show trove -p MemoryCurrent -p MemoryPeak
ps -o rss,etime,args -C java | cut -c1-200
P=$(systemctl show trove -p MainPID --value)
sudo -u "$(ps -o user= -p "$P")" "$(dirname "$(sudo readlink -f /proc/$P/exe)")/jcmd" "$P" GC.heap_info
```
