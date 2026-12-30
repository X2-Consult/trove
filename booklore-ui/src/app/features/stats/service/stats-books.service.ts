import {inject, Injectable} from '@angular/core';
import {HttpClient} from '@angular/common/http';
import {BehaviorSubject, EMPTY, Observable, Subscription, switchMap, take} from 'rxjs';
import {API_CONFIG} from '../../../core/config/api-config';
import {Book} from '../../book/model/book.model';
import {BookState} from '../../book/model/state/book-state.model';
import {BookService} from '../../book/service/book.service';
import {LibraryPagingService} from '../../book/service/library-paging.service';

/**
 * The books the stats charts work from. When the library is paged, a list of just the fields the
 * charts read (`/books/stats-list`), loaded each time a stats page opens and shared by its charts,
 * so the stats pages don't load the whole library. Otherwise the whole library, as before.
 *
 * Charts use it as they used the book state: wait for `bookState$` to be loaded, then read
 * `getCurrentBookState()`. Which of the two it is waits for the settings, since until they arrive
 * the library counts as paged.
 */
@Injectable({providedIn: 'root'})
export class StatsBooksService {
  private readonly http = inject(HttpClient);
  private readonly bookService = inject(BookService);
  private readonly libraryPaging = inject(LibraryPagingService);
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/books/stats-list`;

  private readonly state = new BehaviorSubject<BookState>({books: null, loaded: false, error: null});
  private request: Subscription | null = null;

  readonly bookState$: Observable<BookState> = this.libraryPaging.enabled$.pipe(
    take(1),
    switchMap(paged => paged ? this.state.asObservable() : this.bookService.bookState$)
  );

  /** Read once `bookState$` is loaded, by which time the settings have arrived. */
  getCurrentBookState(): BookState {
    return this.libraryPaging.isEnabled() ? this.state.value : this.bookService.getCurrentBookState();
  }

  /** A stats page opening: load the list again for its charts, if the library is paged. */
  refresh(): void {
    this.request?.unsubscribe();
    this.state.next({books: null, loaded: false, error: null});
    this.request = this.libraryPaging.enabled$.pipe(
      take(1),
      switchMap(paged => paged ? this.http.get<Book[]>(this.url) : EMPTY)
    ).subscribe({
      next: books => this.state.next({books, loaded: true, error: null}),
      error: error => this.state.next({books: null, loaded: true, error: error?.message ?? 'Could not load the books'})
    });
  }
}
