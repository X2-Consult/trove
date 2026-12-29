import {inject, Injectable} from '@angular/core';
import {HttpClient, HttpParams} from '@angular/common/http';
import {Observable} from 'rxjs';
import {map, tap} from 'rxjs/operators';
import {API_CONFIG} from '../../../core/config/api-config';
import {Book, ReadStatus} from '../../book/model/book.model';
import {BookStateService} from '../../book/service/book-state.service';
import {SeriesSummary} from '../model/series.model';

/** One series as the server sends it; see SeriesPage.Summary on the server. */
interface ServerSeriesSummary {
  key: string;
  name: string;
  displayName: string;
  authors: string[];
  bookCount: number;
  readCount: number;
  seriesStatus: ReadStatus;
  lastReadTime: string | null;
  addedOn: string | null;
  coverBookIds: number[];
  nextUnreadId: number | null;
}

interface ServerSeriesPage {
  content: ServerSeriesSummary[];
  books: Book[];
  page: {number: number; size: number; totalElements: number; totalPages: number};
}

export interface SeriesQuery {
  search: string;
  status: string;
  sort: string;
}

export interface SeriesPageResult {
  series: SeriesSummary[];
  total: number;
}

/**
 * The series endpoints that let the series browser and series page work without every book. Books
 * they send are kept in the book state (BookStateService.rememberBooks) so the rest of the app can
 * find them by id.
 */
@Injectable({providedIn: 'root'})
export class SeriesBrowseService {
  private readonly http = inject(HttpClient);
  private readonly bookState = inject(BookStateService);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/series`;

  /** A page of series, searched, filtered and sorted as the series browser does. */
  page(query: SeriesQuery, page: number, size: number): Observable<SeriesPageResult> {
    let params = new HttpParams()
      .set('status', query.status)
      .set('sort', query.sort)
      .set('page', page)
      .set('size', size);
    if (query.search.trim()) {
      params = params.set('query', query.search.trim());
    }
    return this.http.get<ServerSeriesPage>(`${this.url}/page`, {params}).pipe(
      tap(result => this.bookState.rememberBooks(result.books)),
      map(result => {
        const books = new Map(result.books.map(book => [book.id, book]));
        return {
          series: result.content.map(summary => toSummary(summary, books)),
          total: result.page.totalElements
        };
      })
    );
  }

  /** Every book the user can see with this series name, in any series of that name. */
  booksNamed(name: string): Observable<Book[]> {
    return this.http.get<Book[]>(`${this.url}/books`, {params: new HttpParams().set('name', name)}).pipe(
      tap(books => this.bookState.rememberBooks(books))
    );
  }
}

/** The series browser's summary of a series from the server's, which carries only the cards' books. */
function toSummary(summary: ServerSeriesSummary, books: Map<number, Book>): SeriesSummary {
  const coverBooks = summary.coverBookIds.map(id => books.get(id)).filter((book): book is Book => !!book);
  return {
    key: summary.key,
    name: summary.name,
    seriesName: summary.displayName,
    books: coverBooks,
    authors: summary.authors,
    categories: [],
    bookCount: summary.bookCount,
    readCount: summary.readCount,
    progress: summary.bookCount > 0 ? summary.readCount / summary.bookCount : 0,
    seriesStatus: summary.seriesStatus,
    nextUnread: summary.nextUnreadId != null ? books.get(summary.nextUnreadId) ?? null : null,
    lastReadTime: summary.lastReadTime,
    coverBooks,
    addedOn: summary.addedOn
  };
}
