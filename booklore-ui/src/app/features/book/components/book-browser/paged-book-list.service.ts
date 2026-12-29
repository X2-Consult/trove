import {inject, Injectable, OnDestroy} from '@angular/core';
import {BehaviorSubject, Observable, Subject, Subscription} from 'rxjs';
import {debounceTime} from 'rxjs/operators';
import {Book} from '../../model/book.model';
import {BrowsePage, BrowseRequest} from '../../model/browse.model';
import {BookBrowseService} from '../../service/book-browse.service';
import {BookStateService} from '../../service/book-state.service';

/** What the book browser shows from the server: one page, or every page scrolled through so far. */
export interface PagedListState {
  books: Book[] | null;
  loaded: boolean;
  error: string | null;
  /** Matching books; with series collapse, matching items (a series counts once). */
  total: number;
  /** With series collapse: the books inside all the items. */
  totalMembers?: number;
  /** Scroll mode: more pages to load. */
  hasMore: boolean;
  loadingMore: boolean;
}

export interface PagedListQuery {
  request: BrowseRequest;
  /** 0-based; Pages mode only. */
  page: number;
  size: number;
  /** One growing list, a page at a time, instead of numbered pages. */
  scroll: boolean;
}

const EMPTY: PagedListState = {books: null, loaded: false, error: null, total: 0, hasMore: false, loadingMore: false};

/**
 * The book browser's list in paged mode: asks the server for the page the browser shows, or, while
 * scrolling, for the next page to add. A random order stays the same from page to page, because
 * later pages carry the first page's cursor (with its random seed) moved along to their position.
 *
 * Changes to the books shown (a new read status, a new cover) arrive through the book state; see
 * BookStateService.rememberBooks.
 */
@Injectable()
export class PagedBookList implements OnDestroy {
  private readonly browse = inject(BookBrowseService);
  private readonly bookStateService = inject(BookStateService);
  private readonly stateSubject = new BehaviorSubject<PagedListState>(EMPTY);
  private readonly destroy$ = new Subject<void>();

  readonly state$: Observable<PagedListState> = this.stateSubject.asObservable();
  private readonly booksChangedSubject = new Subject<void>();
  /**
   * Books were added to or removed from the library (an upload, a scan, a delete elsewhere), so
   * what's shown may be out of date. Fires a moment after a burst of such changes.
   */
  readonly booksChanged$: Observable<void> = this.booksChangedSubject.pipe(debounceTime(1500));
  private knownIds: Set<number> | null = null;

  private query: PagedListQuery | null = null;
  private requestKey: string | null = null;
  /** The cursor of the first page loaded for the current request, which holds its sort and seed. */
  private seedCursor: string | null = null;
  private loading: Subscription | null = null;
  private stateSubscription: Subscription;
  private lastLoaded = false;
  /** Each book shown, and the copy of it in the book state it was made from. */
  private sources = new WeakMap<Book, Book>();

  constructor() {
    // A book shown here changed somewhere else in the app: show the new copy.
    this.stateSubscription = this.bookStateService.bookState$.subscribe(state => {
      const ids = new Set((state.books ?? []).map(book => book.id));
      const before = this.knownIds;
      this.knownIds = ids;
      if (this.bookStateService.isRemembered(state)) return;
      this.patchBooks(state.books ?? []);
      // The whole library arriving (another screen loaded it) isn't a change.
      if (before && state.loaded === this.lastLoaded && addedOrRemoved(before, ids)) {
        this.booksChangedSubject.next();
      }
      this.lastLoaded = state.loaded;
    });
  }

  get current(): PagedListState {
    return this.stateSubject.value;
  }

  get currentQuery(): PagedListQuery | null {
    return this.query;
  }

  /** Show what this query asks for; nothing happens if it asks for what's already shown. */
  show(query: PagedListQuery): void {
    const requestKey = JSON.stringify([query.request, query.size, query.scroll]);
    const sameRequest = requestKey === this.requestKey;
    if (sameRequest && (query.scroll || query.page === this.query?.page) && !this.current.error) {
      this.query = query;
      return;
    }
    this.query = query;
    if (!sameRequest) {
      this.requestKey = requestKey;
      this.seedCursor = null;
    }
    this.load(false, !sameRequest);
  }

  /** Scroll mode: add the next page. */
  loadMore(): void {
    const state = this.current;
    if (!this.query?.scroll || !state.hasMore || state.loadingMore || !state.loaded) return;
    this.load(true, false);
  }

  /** Load what's shown again, after books were added, removed or moved by something else. */
  refresh(): void {
    if (!this.query) return;
    this.load(false, false, true);
  }

  ngOnDestroy(): void {
    this.loading?.unsubscribe();
    this.stateSubscription.unsubscribe();
    this.destroy$.next();
    this.destroy$.complete();
  }

  /**
   * @param append scroll mode: add the next page to the list
   * @param fresh a different request: clear the list while it loads
   * @param again the same books again: scroll mode reloads as many as are already shown
   */
  private load(append: boolean, fresh: boolean, again = false): void {
    const query = this.query!;
    const previous = this.current;
    this.loading?.unsubscribe();

    let offset: number;
    let size = query.size;
    if (append) {
      offset = previous.books?.length ?? 0;
    } else if (query.scroll) {
      offset = 0;
      if (again) size = Math.min(Math.max(previous.books?.length ?? 0, query.size), 1000);
    } else {
      offset = query.page * query.size;
    }

    this.stateSubject.next(append
      ? {...previous, loadingMore: true}
      : {...(fresh ? EMPTY : previous), loaded: false, error: null, loadingMore: false});

    this.loading = this.fetch(query.request, offset, size).subscribe({
      next: page => {
        if (!this.seedCursor && page.page.cursor) this.seedCursor = page.page.cursor;
        this.rememberSources(page.content);
        const books = append ? [...(previous.books ?? []), ...page.content] : page.content;
        this.stateSubject.next({
          books,
          loaded: true,
          error: null,
          total: page.page.totalElements,
          totalMembers: page.page.totalMembers,
          hasMore: query.scroll && books.length < page.page.totalElements,
          loadingMore: false
        });
      },
      error: () => {
        this.stateSubject.next(append
          ? {...previous, loadingMore: false}
          : {...EMPTY, loaded: true, error: 'Failed to load books'});
      }
    });
  }

  /** A page starting at this offset. A random order continues from the first page's cursor. */
  private fetch(request: BrowseRequest, offset: number, size: number): Observable<BrowsePage<Book>> {
    const cursor = this.seedCursor && isRandom(request) ? moveCursor(this.seedCursor, offset, size) : null;
    if (cursor) {
      return this.browse.page(request, 0, size, cursor);
    }
    // Without a cursor the server pages by number, so the offset must fall on a page boundary.
    return this.browse.page(request, Math.floor(offset / size), size);
  }

  private rememberSources(shown: Book[]): void {
    const known = new Map((this.bookStateService.getCurrentBookState().books ?? []).map(book => [book.id, book]));
    for (const book of shown) {
      const source = known.get(book.id);
      if (source) this.sources.set(book, source);
    }
  }

  private patchBooks(known: Book[]): void {
    const state = this.current;
    if (!state.books?.length || known.length === 0) return;
    const byId = new Map(known.map(book => [book.id, book]));
    let changed = false;
    const books = state.books.map(book => {
      const updated = byId.get(book.id);
      if (!updated || updated === this.sources.get(book)) return book;
      changed = true;
      // A collapsed series keeps its series fields; only the book itself changed.
      const shown = book.seriesBookIds ? {...updated, seriesBookIds: book.seriesBookIds, seriesCount: book.seriesCount} : updated;
      this.sources.set(shown, updated);
      return shown;
    });
    if (changed) this.stateSubject.next({...state, books});
  }
}

function addedOrRemoved(before: Set<number>, after: Set<number>): boolean {
  if (before.size !== after.size) return true;
  for (const id of after) {
    if (!before.has(id)) return true;
  }
  return false;
}

function isRandom(request: BrowseRequest): boolean {
  return (request.sort ?? '').split(',').some(key => key.replace(/^-/, '') === 'random');
}

/**
 * The server's cursor (base64url JSON: o offset, l limit, s sort, f filter fingerprint, r random
 * seed; CursorState.java) moved to another offset and page size, so the seed carries over.
 */
export function moveCursor(cursor: string, offset: number, size: number): string | null {
  try {
    const base64 = cursor.replace(/-/g, '+').replace(/_/g, '/');
    const state = JSON.parse(atob(base64 + '='.repeat((4 - base64.length % 4) % 4)));
    return btoa(JSON.stringify({...state, o: offset, l: size}))
      .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  } catch {
    return null;
  }
}
