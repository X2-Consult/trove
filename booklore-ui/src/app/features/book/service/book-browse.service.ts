import {inject, Injectable} from '@angular/core';
import {HttpClient, HttpParams} from '@angular/common/http';
import {EMPTY, forkJoin, Observable, of} from 'rxjs';
import {expand, map, reduce, tap} from 'rxjs/operators';
import {API_CONFIG} from '../../../core/config/api-config';
import {Book} from '../model/book.model';
import {BookCounts, BrowsePage, BrowseRequest, FacetGroupsResponse, FacetValues} from '../model/browse.model';
import {BookStateService} from './book-state.service';

/** The server's largest page; also the most values a facet lists at once. */
export const MAX_BROWSE_PAGE_SIZE = 1000;
const BATCH_SIZE = 500;
/**
 * Dialogs for a selection list at most this many of its titles, so selecting thousands of books
 * doesn't load them all just to list them; the action itself goes by ID.
 */
export const LISTED_TITLES = 100;

/**
 * The server's book browse endpoints. Books from a page are kept in the book state (see
 * BookStateService.rememberBooks) so the rest of the app can find them by id.
 */
@Injectable({providedIn: 'root'})
export class BookBrowseService {
  private readonly http = inject(HttpClient);
  private readonly bookState = inject(BookStateService);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/books`;

  /** A page of books. A cursor from an earlier page continues its sort and random order. */
  page(request: BrowseRequest, page: number, size: number, cursor?: string): Observable<BrowsePage<Book>> {
    let params = this.params(request).set('size', size);
    params = cursor ? params.set('cursor', cursor) : params.set('page', page);
    if (request.collapseSeries) {
      params = params.set('collapse_series', true);
    }
    return this.http.get<BrowsePage<Book>>(`${this.url}/page`, {params}).pipe(
      tap(result => this.bookState.rememberBooks(result.content.map(asSingleBook))),
      map(result => ({...result, content: result.content.map(withSeriesCount)}))
    );
  }

  /**
   * Every matching book, a page of the largest size at a time, for a page that shows all of them
   * (such as an author's books). With no sort, in ID order; don't give a random one, or the pages won't fit together.
   */
  allBooks(request: BrowseRequest): Observable<Book[]> {
    return this.page(request, 0, MAX_BROWSE_PAGE_SIZE).pipe(
      expand((result, index) => {
        const loaded = (index + 1) * MAX_BROWSE_PAGE_SIZE;
        return loaded < result.page.totalElements && result.content.length > 0
          ? this.page(request, index + 1, MAX_BROWSE_PAGE_SIZE)
          : EMPTY;
      }),
      reduce((books, result) => books.concat(result.content), [] as Book[])
    );
  }

  /** Every matching book id, in order, for selecting across pages. */
  ids(request: BrowseRequest): Observable<number[]> {
    return this.http.get<number[]>(`${this.url}/ids`, {params: this.params(request)});
  }

  /** One facet's values and counts, scoped by the request; `search` narrows a facet of names. */
  facet(name: string, request: BrowseRequest, search?: string, size = 100, page = 0): Observable<FacetValues> {
    let params = this.params(request).set('size', size);
    if (page > 0) {
      params = params.set('page', page);
    }
    if (search?.trim()) {
      params = params.set('search', search.trim());
    }
    return this.http.get<FacetGroupsResponse>(`${this.url}/facets/${encodeURIComponent(name)}`, {params}).pipe(
      map(response => {
        const group = response.facets.find(g => g.metadata?.key === name) ?? response.facets[0];
        const links = group?.links ?? [];
        const range = links.find(link => link.templated);
        const hasMore = (response.links ?? []).some(link => rels(link.rel).includes('next'));
        return {
          values: links.filter(link => !link.templated && link.value != null).map(link => ({
            value: link.value!,
            title: link.title ?? link.value!,
            count: link.properties?.numberOfItems ?? 0
          })),
          min: range?.properties?.min,
          max: range?.properties?.max,
          hasMore
        };
      })
    );
  }

  /** Every value of a facet among the books the user can see, for a list to choose from. */
  allFacetValues(name: string): Observable<string[]> {
    return this.facet(name, {facets: []}, undefined, MAX_BROWSE_PAGE_SIZE).pipe(
      expand((result, index) => result.hasMore && result.values.length > 0
        ? this.facet(name, {facets: []}, undefined, MAX_BROWSE_PAGE_SIZE, index + 1)
        : EMPTY),
      reduce((values, result) => values.concat(result.values.map(v => v.value)), [] as string[])
    );
  }

  /** Which facets have any values among the books the request matches, by facet key. */
  facetsWithValues(request: BrowseRequest): Observable<Record<string, boolean>> {
    return this.http.get<FacetGroupsResponse>(`${this.url}/facets`, {params: this.params(request)}).pipe(
      map(response => Object.fromEntries(response.facets
        .filter(group => group.metadata?.rel === 'facet')
        .map(group => [group.metadata.key, group.metadata.hasItems !== false])))
    );
  }

  /** The sidebar counts: all books, unshelved, each library, own shelf and magic shelf, and series. */
  counts(): Observable<BookCounts> {
    return this.http.get<BookCounts>(`${this.url}/counts`);
  }

  /**
   * Books by id: those already loaded from the state, the rest from the server in batches. For
   * actions on a selection that spans pages.
   */
  booksByIds(ids: number[]): Observable<Book[]> {
    const known = new Map((this.bookState.getCurrentBookState().books ?? []).map(book => [book.id, book]));
    const missing = ids.filter(id => !known.has(id));
    if (missing.length === 0) {
      return of(ids.map(id => known.get(id)!));
    }
    return this.fetchByIds(missing).pipe(
      tap(books => this.bookState.rememberBooks(books)),
      map(books => {
        books.forEach(book => known.set(book.id, book));
        return ids.map(id => known.get(id)).filter((book): book is Book => !!book);
      })
    );
  }

  /** Books by id from the server, in batches, whether they're loaded or not. Books that are gone are left out. */
  fetchByIds(ids: number[]): Observable<Book[]> {
    if (ids.length === 0) return of([]);
    const batches: Observable<Book[]>[] = [];
    for (let i = 0; i < ids.length; i += BATCH_SIZE) {
      const batch = ids.slice(i, i + BATCH_SIZE);
      batches.push(this.http.get<Book[]>(`${this.url}/batch`, {params: new HttpParams().set('ids', batch.join(','))}));
    }
    return forkJoin(batches).pipe(map(results => results.flat()));
  }

  private params(request: BrowseRequest): HttpParams {
    let params = new HttpParams();
    for (const facet of request.facets) {
      params = params.append('facet', facet);
    }
    if (request.facetLogic) {
      params = params.set('facet_logic', request.facetLogic);
    }
    if (request.query?.trim()) {
      params = params.set('query', request.query.trim());
    }
    if (request.sort) {
      params = params.set('sort', request.sort);
    }
    return params;
  }
}

function rels(rel: string | string[]): string[] {
  return Array.isArray(rel) ? rel : rel.split(' ');
}

/** The book itself, without the series it stands for when the series is collapsed. */
function asSingleBook(book: Book): Book {
  if (!book.seriesBookIds) return book;
  const single = {...book};
  delete single.seriesBookIds;
  delete single.seriesCount;
  return single;
}

/** A collapsed series arrives as one book with its series' ids; the card shows how many. */
function withSeriesCount(book: Book): Book {
  return book.seriesBookIds?.length ? {...book, seriesCount: book.seriesBookIds.length} : book;
}
