import {inject, Injectable} from '@angular/core';
import {concat, EMPTY, first, forkJoin, from, Observable, of, throwError} from 'rxjs';
import {HttpClient, HttpParams} from '@angular/common/http';
import {catchError, concatMap, distinctUntilChanged, filter, finalize, ignoreElements, map, reduce, shareReplay, tap} from 'rxjs/operators';
import {Book, BookDeletionResponse, BookRecommendation, BookSetting, BookStatusUpdateResponse, BookType, CreatePhysicalBookRequest, PersonalRatingUpdateResponse, ReadStatus} from '../model/book.model';
import {BookState} from '../model/state/book-state.model';
import {API_CONFIG} from '../../../core/config/api-config';
import {findSeriesOfBook} from '../../../shared/util/series-grouping';
import {MessageService} from 'primeng/api';
import {ResetProgressType} from '../../../shared/constants/reset-progress-type';
import {AuthService} from '../../../shared/service/auth.service';
import {Router} from '@angular/router';
import {BookStateService} from './book-state.service';
import {BookSocketService} from './book-socket.service';
import {BookPatchService} from './book-patch.service';
import {TranslocoService} from '@jsverse/transloco';
import {LibraryPagingService} from './library-paging.service';
import {SeriesBrowseService} from '../../series-browser/service/series-browse.service';
import {BookBrowseService} from './book-browse.service';

/** Books deleted per request; keeps the id list in the URL well under server limits. */
const DELETE_BATCH_SIZE = 500;

@Injectable({
  providedIn: 'root',
})
export class BookService {

  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/books`;

  private http = inject(HttpClient);
  private messageService = inject(MessageService);
  private authService = inject(AuthService);
  private router = inject(Router);
  private bookStateService = inject(BookStateService);
  private bookSocketService = inject(BookSocketService);
  private bookPatchService = inject(BookPatchService);
  private readonly t = inject(TranslocoService);
  private readonly libraryPaging = inject(LibraryPagingService);
  private readonly seriesBrowse = inject(SeriesBrowseService);
  private readonly bookBrowse = inject(BookBrowseService);

  private loading$: Observable<Book[]> | null = null;

  constructor() {
    this.authService.token$.pipe(
      distinctUntilChanged()
    ).subscribe(token => {
      if (token === null) {
        this.bookStateService.resetBookState();
        this.loading$ = null;
      } else {
        const current = this.bookStateService.getCurrentBookState();
        if (current.loaded && !current.books) {
          this.bookStateService.updateBookState({
            books: null,
            loaded: false,
            error: null,
          });
          this.loading$ = null;
        }
      }
    });
  }

  /*------------------ State Management ------------------*/

  bookState$ = this.bookStateService.bookState$.pipe(
    tap(state => {
      if (!state.loaded && !state.error && !this.loading$) {
        this.loading$ = this.fetchBooks().pipe(
          shareReplay(1),
          finalize(() => (this.loading$ = null))
        );
        this.loading$.subscribe();
      }
    })
  );

  /**
   * The book state as far as it's loaded, without loading the whole library when it's paged; when
   * it isn't, the same as bookState$.
   */
  knownBookState$(): Observable<BookState> {
    return this.isPaged() ? this.bookStateService.bookState$ : this.bookState$;
  }

  /**
   * The book state with this book in it: when the library is paged, the book comes from the server
   * if it isn't loaded, and the whole library isn't loaded; when it isn't, the same as bookState$.
   */
  bookStateWith(bookId: number): Observable<BookState> {
    if (!this.isPaged()) return this.bookState$;
    return concat(this.getBook(bookId).pipe(ignoreElements(), catchError(() => EMPTY)), this.bookStateService.bookState$);
  }

  /** As bookStateWith, for several books: those that aren't loaded come from the server in batches. */
  bookStateWithBooks(bookIds: number[]): Observable<BookState> {
    if (!this.isPaged()) return this.bookState$;
    return concat(this.bookBrowse.booksByIds(bookIds).pipe(ignoreElements(), catchError(() => EMPTY)), this.bookStateService.bookState$);
  }

  /** Paged on the server, with the whole library not loaded (another page may have loaded it). */
  private isPaged(): boolean {
    return this.libraryPaging.isEnabled() && !this.bookStateService.getCurrentBookState().loaded;
  }

  getCurrentBookState(): BookState {
    return this.bookStateService.getCurrentBookState();
  }

  private fetchBooks(): Observable<Book[]> {
    return this.http.get<Book[]>(this.url).pipe(
      map(bookList => {
        this.bookStateService.updateBookState({
          books: bookList,
          loaded: true,
          error: null,
        });
        return bookList;
      }),
      catchError(error => {
        const curr = this.bookStateService.getCurrentBookState();
        this.bookStateService.updateBookState({
          books: curr.books,
          loaded: true,
          error: error.message,
        });
        throw error;
      })
    );
  }

  refreshBooks(): void {
    if (this.isPaged()) {
      this.reloadKnownBooks();
      return;
    }
    this.http.get<Book[]>(this.url).pipe(
      tap(bookList => {
        this.bookStateService.updateBookState({
          books: bookList,
          loaded: true,
          error: null,
        });
      }),
      catchError(error => {
        this.bookStateService.updateBookState({
          books: null,
          loaded: true,
          error: error.message,
        });
        return of(null);
      })
    ).subscribe();
  }

  /**
   * Paged: loads the books the app holds again, not the whole library, after a change that could
   * touch any of them (a metadata merge, a library's settings). Pages showing them update in place,
   * and pages and counts that a book leaving or arriving changes load again.
   */
  private reloadKnownBooks(): void {
    const ids = (this.bookStateService.getCurrentBookState().books ?? []).map(book => book.id);
    if (ids.length === 0) return;
    const asked = new Set(ids);
    this.bookBrowse.fetchByIds(ids).subscribe({
      next: fresh => {
        const byId = new Map(fresh.map(book => [book.id, book]));
        const current = this.bookStateService.getCurrentBookState();
        // Books added while these loaded stay; those asked for and not sent back are gone.
        const books = (current.books ?? [])
          .filter(book => !asked.has(book.id) || byId.has(book.id))
          .map(book => byId.get(book.id) ?? book);
        this.bookStateService.updateBookState({...current, books});
      },
      // The books held stay as they were.
      error: () => undefined
    });
  }

  removeBooksByLibraryId(libraryId: number): void {
    const currentState = this.bookStateService.getCurrentBookState();
    const currentBooks = currentState.books || [];
    const filteredBooks = currentBooks.filter(book => book.libraryId !== libraryId);
    this.bookStateService.updateBookState({...currentState, books: filteredBooks});
  }

  removeBooksFromShelf(shelfId: number): void {
    const currentState = this.bookStateService.getCurrentBookState();
    const currentBooks = currentState.books || [];
    const updatedBooks = currentBooks.map(book => ({
      ...book,
      shelves: book.shelves?.filter(shelf => shelf.id !== shelfId),
    }));
    this.bookStateService.updateBookState({...currentState, books: updatedBooks});
  }

  /*------------------ Book Retrieval ------------------*/

  getBookByIdFromState(bookId: number): Book | undefined {
    const currentState = this.bookStateService.getCurrentBookState();
    return currentState.books?.find(book => +book.id === +bookId);
  }

  getBooksByIdsFromState(bookIds: number[]): Book[] {
    const currentState = this.bookStateService.getCurrentBookState();
    if (!currentState.books || bookIds.length === 0) return [];

    const idSet = new Set(bookIds.map(id => +id));
    return currentState.books.filter(book => idSet.has(+book.id));
  }

  getBookByIdFromAPI(bookId: number, withDescription: boolean): Observable<Book> {
    return this.http.get<Book>(`${this.url}/${bookId}`, {
      params: {
        withDescription: withDescription.toString()
      }
    });
  }

  /**
   * A book from those loaded, or else from the server (without its description), which is then kept
   * in the book state. For pages that open a book by id when the whole library isn't loaded.
   */
  getBook(bookId: number): Observable<Book> {
    const known = this.getBookByIdFromState(bookId);
    if (known) return of(known);
    return this.getBookByIdFromAPI(bookId, false).pipe(
      tap(book => this.bookStateService.rememberBooks([book]))
    );
  }

  getBooksInSeries(bookId: number): Observable<Book[]> {
    if (this.isPaged()) {
      // Only this series' name from the server, not the whole library.
      return this.getBook(bookId).pipe(
        concatMap(book => book.metadata?.seriesName
          ? this.seriesBrowse.booksNamed(book.metadata.seriesName).pipe(
            map(books => findSeriesOfBook(books, bookId)?.books ?? []))
          : of([]))
      );
    }
    return this.bookState$.pipe(
      filter(state => state.loaded),
      first(),
      map(state => {
        // Only the book's own series when different authors share its name (series-grouping.ts).
        return findSeriesOfBook(state.books || [], bookId)?.books ?? [];
      })
    );
  }

  getBookRecommendations(bookId: number, limit: number = 20): Observable<BookRecommendation[]> {
    return this.http.get<BookRecommendation[]>(`${this.url}/${bookId}/recommendations`, {
      params: {limit: limit.toString()}
    });
  }

  /*------------------ Book Operations ------------------*/

  deleteBooks(ids: Set<number>): Observable<BookDeletionResponse> {
    const idList = Array.from(ids);
    // The ids go in the URL, and servers cap URL length (nginx at 8 KB by default), so a large
    // selection is deleted a batch at a time; each batch leaves the library view as it completes.
    const batches: number[][] = [];
    for (let i = 0; i < idList.length; i += DELETE_BATCH_SIZE) {
      batches.push(idList.slice(i, i + DELETE_BATCH_SIZE));
    }

    return from(batches).pipe(
      concatMap(batch => this.http.delete<BookDeletionResponse>(this.url, {params: new HttpParams().set('ids', batch.join(','))}).pipe(
        tap(() => {
          const batchIds = new Set(batch);
          const currentState = this.bookStateService.getCurrentBookState();
          // Keeps "loaded" as it was: with paging, the state may hold only the books pages showed.
          this.bookStateService.updateBookState({
            ...currentState,
            books: (currentState.books || []).filter(book => !batchIds.has(book.id)),
            error: null,
          });
        })
      )),
      reduce<BookDeletionResponse, BookDeletionResponse>((all, response) => ({
        deleted: [...all.deleted, ...(response.deleted || [])],
        failedFileDeletions: [...all.failedFileDeletions, ...(response.failedFileDeletions || [])],
      }), {deleted: [], failedFileDeletions: []}),
      tap(response => {

        if (response.failedFileDeletions?.length > 0) {
          this.messageService.add({
            severity: 'warn',
            summary: this.t.translate('book.bookService.toast.someFilesNotDeletedSummary'),
            detail: this.t.translate('book.bookService.toast.someFilesNotDeletedDetail', {fileNames: response.failedFileDeletions.join(', ')}),
          });
        } else {
          this.messageService.add({
            severity: 'success',
            summary: this.t.translate('book.bookService.toast.booksDeletedSummary'),
            detail: this.t.translate('book.bookService.toast.booksDeletedDetail', {count: idList.length}),
          });
        }
      }),
      catchError(error => {
        this.messageService.add({
          severity: 'error',
          summary: this.t.translate('book.bookService.toast.deleteFailedSummary'),
          detail: error?.error?.message || error?.message || this.t.translate('book.bookService.toast.deleteFailedDetail'),
        });
        return throwError(() => error);
      })
    );
  }

  updateBookShelves(bookIds: Set<number | undefined>, shelvesToAssign: Set<number | null | undefined>, shelvesToUnassign: Set<number | null | undefined>): Observable<Book[]> {
    return this.bookPatchService.updateBookShelves(bookIds, shelvesToAssign, shelvesToUnassign).pipe(
      catchError(error => {
        const currentState = this.bookStateService.getCurrentBookState();
        this.bookStateService.updateBookState({...currentState, error: error.message});
        throw error;
      })
    );
  }

  /** Of these ISBNs, those a book in the library already has (upper case), asked of the server 1,000 at a time. */
  existingIsbns(libraryId: number, isbns: string[]): Observable<string[]> {
    if (isbns.length === 0) return of([]);
    const requests: Observable<string[]>[] = [];
    for (let i = 0; i < isbns.length; i += 1000) {
      requests.push(this.http.post<string[]>(`${this.url}/existing-isbns`, {libraryId, isbns: isbns.slice(i, i + 1000)}));
    }
    return forkJoin(requests).pipe(map(found => found.flat()));
  }

  createPhysicalBook(request: CreatePhysicalBookRequest): Observable<Book> {
    return this.http.post<Book>(`${this.url}/physical`, request).pipe(
      tap(newBook => {
        const currentState = this.bookStateService.getCurrentBookState();
        const updatedBooks = [...(currentState.books || []), newBook];
        this.bookStateService.updateBookState({
          ...currentState,
          books: updatedBooks
        });
        this.messageService.add({
          severity: 'success',
          summary: this.t.translate('book.bookService.toast.physicalBookCreatedSummary'),
          detail: this.t.translate('book.bookService.toast.physicalBookCreatedDetail', {title: newBook.metadata?.title || 'Book'})
        });
      }),
      catchError(error => {
        this.messageService.add({
          severity: 'error',
          summary: this.t.translate('book.bookService.toast.creationFailedSummary'),
          detail: error?.error?.message || error?.message || this.t.translate('book.bookService.toast.creationFailedDetail')
        });
        return throwError(() => error);
      })
    );
  }

  togglePhysicalFlag(bookId: number, physical: boolean): Observable<Book> {
    return this.http.patch<Book>(`${this.url}/${bookId}/physical`, null, {params: {physical}}).pipe(
      tap(updatedBook => {
        const currentState = this.bookStateService.getCurrentBookState();
        const updatedBooks = (currentState.books || []).map(b => b.id === bookId ? {...b, isPhysical: physical} : b);
        this.bookStateService.updateBookState({...currentState, books: updatedBooks});
      })
    );
  }

  /*------------------ Reading & Viewer Settings ------------------*/

  readBook(bookId: number, reader?: 'epub-streaming', explicitBookType?: BookType): void {
    // A book not loaded yet (the library is paged) comes from the server.
    this.getBook(bookId).subscribe({
      next: book => this.openReader(book, reader, explicitBookType),
      error: () => console.error('Book not found')
    });
  }

  private openReader(book: Book, reader?: 'epub-streaming', explicitBookType?: BookType): void {
    const bookType: BookType | undefined = explicitBookType ?? book.primaryFile?.bookType;
    const isAlternativeFormat = explicitBookType && explicitBookType !== book.primaryFile?.bookType;

    let baseUrl: string | null = null;
    let queryParams: Record<string, any> = {};

    switch (bookType) {
      case 'PDF':
        baseUrl = 'pdf-reader';
        break;

      case 'EPUB':
        baseUrl = 'ebook-reader';
        if (reader === 'epub-streaming') {
          queryParams['streaming'] = true;
        }
        break;

      case 'FB2':
      case 'MOBI':
      case 'AZW3':
        baseUrl = 'ebook-reader';
        break;

      case 'CBX':
        baseUrl = 'cbx-reader';
        break;

      case 'AUDIOBOOK':
        baseUrl = 'audiobook-player';
        break;
    }

    if (!baseUrl) {
      console.error('Unsupported book type:', bookType);
      return;
    }

    if (isAlternativeFormat) {
      queryParams['bookType'] = bookType;
    }

    const hasQueryParams = Object.keys(queryParams).length > 0;
    this.router.navigate([`/${baseUrl}/book/${book.id}`], hasQueryParams ? {queryParams} : undefined);

    this.updateLastReadTime(book.id);
  }

  getBookSetting(bookId: number, bookFileId: number): Observable<BookSetting> {
    return this.http.get<BookSetting>(`${this.url}/${bookId}/viewer-setting?bookFileId=${bookFileId}`);
  }

  updateViewerSetting(bookSetting: BookSetting, bookId: number): Observable<void> {
    return this.http.put<void>(`${this.url}/${bookId}/viewer-setting`, bookSetting);
  }

  /*------------------ Progress & Status Tracking ------------------*/

  updateLastReadTime(bookId: number): void {
    this.bookPatchService.updateLastReadTime(bookId);
  }

  savePdfProgress(bookId: number, page: number, percentage: number, bookFileId?: number): Observable<void> {
    return this.bookPatchService.savePdfProgress(bookId, page, percentage, bookFileId);
  }

  saveCbxProgress(bookId: number, page: number, percentage: number, bookFileId?: number): Observable<void> {
    return this.bookPatchService.saveCbxProgress(bookId, page, percentage, bookFileId);
  }

  updateDateFinished(bookId: number, dateFinished: string | null): Observable<void> {
    return this.bookPatchService.updateDateFinished(bookId, dateFinished);
  }

  resetProgress(bookIds: number | number[], type: ResetProgressType): Observable<BookStatusUpdateResponse[]> {
    return this.bookPatchService.resetProgress(bookIds, type);
  }

  updateBookReadStatus(bookIds: number | number[], status: ReadStatus): Observable<BookStatusUpdateResponse[]> {
    return this.bookPatchService.updateBookReadStatus(bookIds, status);
  }

  /*------------------ Personal Rating ------------------*/

  resetPersonalRating(bookIds: number | number[]): Observable<PersonalRatingUpdateResponse[]> {
    return this.bookPatchService.resetPersonalRating(bookIds);
  }

  updatePersonalRating(bookIds: number | number[], rating: number): Observable<PersonalRatingUpdateResponse[]> {
    return this.bookPatchService.updatePersonalRating(bookIds, rating);
  }

  /*------------------ Websocket Handlers ------------------*/

  handleNewlyCreatedBook(book: Book): void {
    this.bookSocketService.handleNewlyCreatedBook(book);
  }

  handleRemovedBookIds(removedBookIds: number[]): void {
    this.bookSocketService.handleRemovedBookIds(removedBookIds);
  }

  handleBookUpdate(updatedBook: Book): void {
    this.bookSocketService.handleBookUpdate(updatedBook);
  }

  handleMultipleBookUpdates(updatedBooks: Book[]): void {
    this.bookSocketService.handleMultipleBookUpdates(updatedBooks);
  }

  handleMultipleBookCoverPatches(patches: { id: number; coverUpdatedOn: string }[]): void {
    this.bookSocketService.handleMultipleBookCoverPatches(patches);
  }
}
