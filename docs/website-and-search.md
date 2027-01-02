# Website and search engine visibility

Trove's public site is **https://x2-consult.github.io/trove/**: a landing page plus the in-app help pages.
It's there so that people asking search engines or AI assistants (ChatGPT, Claude, Perplexity, Gemini,
Copilot) for a self-hosted ebook, comic or audiobook server can find Trove.

## How it works

- **Source:** `site/` (landing page, `llms.txt`, `robots.txt`, IndexNow key file) and the help pages in
  `booklore-ui/public/docs/`.
- **Build:** `scripts/build-site.py` assembles them into one folder. It adds a description, canonical
  link and social-card tags to every help page, points the in-app "Back to Trove" link at the landing
  page, and generates `sitemap.xml`. To preview it: `python3 scripts/build-site.py --out /tmp/site`.
- **Publishing:** `.github/workflows/pages.yml` publishes the site when a push to `master` touches any of
  those files, and can also be run by hand from the Actions tab. After publishing, it sends every page in
  the sitemap to IndexNow, which Bing, Yandex, Naver, Seznam and others use. The key is public by design;
  its file is `site/ccd5fa2d9379bc0061d1a997539038ad.txt`.
- **Self-hosted servers stay out of search:** each server's `robots.txt` (`booklore-ui/public/robots.txt`)
  disallows all crawlers, and its pages send `X-Robots-Tag: noindex, nofollow` (`SecurityConfig`). Someone's
  private library, if it's reachable from the internet, won't turn up in search results or AI answers.
- **Keeping it current:** the landing page and `llms.txt` describe Trove's features and formats. Update
  them when a headline feature or a supported format changes.

## Known limitation

Crawlers only read `robots.txt` at the root of a domain (`x2-consult.github.io/robots.txt`), so the
site's own `/trove/robots.txt` and its sitemap pointer are ignored. Nothing is blocked, because no root
`robots.txt` means everything is allowed, but the sitemap has to be submitted by hand (below). A custom
domain would fix this: set `SITE_URL` in the workflow and add a `CNAME`.

## Status

### Done

- [x] Public site live on GitHub Pages: 58 pages, `sitemap.xml`, `llms.txt`, structured data (Oct 2026)
- [x] IndexNow submission after each publish (first run 17 Oct 2026, run 38997438827)
- [x] Self-hosted servers send `noindex` and a disallow-all `robots.txt`
- [x] README intro written around the terms people search for, with links to the site
- [x] GitHub About box: description, website and topics
- [x] Landing page, `llms.txt` and README updated for v1.1.0 (Jan 2027): big libraries, more metadata
      sources, Metadata Score. "Full-text search" reworded, since library search covers titles,
      authors, series and ISBNs, and only the reader searches inside a book. Goes live at the next
      promotion to `master`.

### Outstanding

- [x] **GitHub topic fix:** in the repo's About box, replace `self-hosted-runner` with `self-hosted`.
      The former is about GitHub Actions runners.
- [x] **Google Search Console** (needed for Google Search, Gemini and Google's AI answers): verified
      with an HTML tag in `site/index.html` and `sitemap.xml` submitted, 2 Jan 2027 (v1.1.1). Keep the
      tag: removing it unverifies the site. The steps, for reference:
  1. At https://search.google.com/search-console, choose **Add property**, then **URL prefix**, and
     enter `https://x2-consult.github.io/trove/`.
  2. Choose **HTML tag** for verification and give Claude the `content="..."` value (it isn't secret).
     Claude adds the tag to `site/index.html`, then it's promoted to `master` so the site republishes.
  3. Back in Search Console, click **Verify**, then **Sitemaps**, and submit `sitemap.xml`.
- [x] **Bing Webmaster Tools**: imported from Google Search Console, 2 Jan 2027. It's for Bing's search
      reports; IndexNow already gets the pages indexed. (At https://www.bing.com/webmasters, choose
      **Import from Google Search Console**.)
- [ ] **Listings on other sites.** AI assistants lean heavily on what other sites say about a project,
      so these matter as much as the site itself:
  - [ ] awesome-selfhosted (https://github.com/awesome-selfhosted/awesome-selfhosted-data), under the
        Document Management / E-books section. Details in *Listing details* below. **Not before
        27 Feb 2027**, and it must be written and sent by you.
  - [ ] selfh.st (https://selfh.st/apps/): submit the app at https://selfh.st/submit.
  - [ ] AlternativeTo (https://alternativeto.net): add Trove as an alternative to Calibre-Web, Kavita,
        Komga, BookLore and Grimmory.
  - [ ] A launch post on r/selfhosted.
- [ ] **Check after a few weeks:** ask ChatGPT, Claude and Perplexity for "a self-hosted ebook library
      server" or "a BookLore alternative" and see whether Trove comes up. Use Bing's `site:` search,
      `site:x2-consult.github.io/trove`, to confirm the pages are indexed.
      *2 Jan 2027:* a general web search found nothing from the site or the repo yet. Searches for
      "trove" are dominated by the video game of that name and the National Library of Australia's
      Trove, so pages and listings should always say "Trove ebook library" or similar, not just "Trove".
      Google Search Console and the listings are what's missing.

## Listing details

What the listing sites ask for, checked in January 2027.

**Facts every listing needs**

| | |
|---|---|
| Name | Trove |
| Website | https://x2-consult.github.io/trove/ |
| Source code | https://github.com/X2-Consult/trove |
| Licence | GNU AGPL v3 (SPDX `AGPL-3.0`) |
| Runs on | Docker or Podman (`ghcr.io/x2-consult/trove`, amd64 and arm64), Helm, or native Linux (Java 25, PostgreSQL) |
| Logo | https://x2-consult.github.io/trove/trove-mark-gradient.svg, or the PNGs in `assets/brand/trove/exports/` (`app-icon-512.png`) |
| Alternative to | Calibre-Web, Kavita, Komga, BookLore, Grimmory |
| Differences from BookLore | https://github.com/X2-Consult/trove#-whats-different-from-booklore |

**awesome-selfhosted** (rules in its `CONTRIBUTING.md` and pull request template):

- **Machine-generated contributions aren't allowed and get the sender banned.** Write the entry and the
  pull request yourself; don't paste text written by Claude.
- The project must have been **first released more than 4 months ago**, counted from a published
  GitHub release. Trove's first was v1.0.1 on 27 Oct 2026 (v1.0.0 was only a tag), so submit on or
  after **27 Feb 2027**.
- It must be actively maintained, with working installation instructions, and not already listed.
  Grimmory is listed; BookLore isn't.
- One file per pull request, `software/trove.yml`, with `name`, `website_url`, `source_code_url`,
  `description`, `licenses`, `platforms`, `tags`, and optionally `icon_url`. Use `AGPL-3.0`, the
  platforms `Java` and `Docker`, and the tag `Document Management - E-books`. Kavita's and Grimmory's
  entries in that repo show the shape.
- The description: under 250 characters, sentence case, without "free", "open-source" or "self-hosted".
  End it with `(fork of BookLore)`, and put the link to the list of differences in the pull request.
  It can also end with `(alternative to ...)`.
- Maintainers merge about a week after approval.

**selfh.st:** the form at https://selfh.st/submit (it couldn't be read automatically, so check its fields
in a browser). No stated requirements on stars or age.

**AlternativeTo:** needs an account; add the app from the site, list it as an alternative to the
products above, and choose Linux, Self-Hosted and Web as platforms. A short description to adapt:
*A library server for ebooks, comics and audiobooks that you run on your own server or NAS. It has a
browser reader, automatic metadata, multiple users, and Kobo, KOReader and OPDS sync, and stays quick
with libraries of tens of thousands of books.*

**r/selfhosted:**
- Read the subreddit's sidebar rules first: they set when project posts are allowed and which flair to
  use. Reddit can't be read automatically, so this couldn't be checked.
- Be upfront that Trove is built with AI assistance. The commits say so (`Co-Authored-By: Claude`),
  and projects that hid it have lost trust.
- Points worth covering:
  - why it exists: BookLore was abandoned;
  - how it differs from Grimmory: PostgreSQL, a native installer, big libraries (browsing close to
    60,000 books ran in a 512 MB heap), security fixes;
  - moving from BookLore keeps libraries, users, progress and devices;
  - the install options.
