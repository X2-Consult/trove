import {Injectable} from '@angular/core';
import {BehaviorSubject} from 'rxjs';
import {BookState} from '../model/state/book-state.model';
import {Book} from '../model/book.model';

@Injectable({
  providedIn: 'root',
})
export class BookStateService {
  private bookStateSubject = new BehaviorSubject<BookState>({
    books: null,
    loaded: false,
    error: null,
  });

  public readonly bookState$ = this.bookStateSubject.asObservable();

  getCurrentBookState(): BookState {
    return this.bookStateSubject.value;
  }

  updateBookState(state: BookState): void {
    this.bookStateSubject.next(state);
  }

  /**
   * Keeps books the paged views have loaded, so actions that look a book up by id (reading it, its
   * menu, the shelf and read status changes) find it, and their updates reach the page showing it.
   * Until the full list has loaded, the state holds just these books and stays "not loaded", so a
   * screen that needs the whole library still fetches it.
   */
  rememberBooks(books: Book[]): void {
    if (books.length === 0) return;
    const current = this.bookStateSubject.value;
    const known = current.books ?? [];
    const incoming = new Map(books.map(book => [book.id, book]));
    const merged = known.map(book => incoming.get(book.id) ?? book);
    const knownIds = new Set(known.map(book => book.id));
    for (const book of books) {
      if (!knownIds.has(book.id)) merged.push(book);
    }
    this.lastRemembered = {...current, books: merged};
    this.bookStateSubject.next(this.lastRemembered);
  }

  /** Whether this state came from rememberBooks, not from a change to a book. */
  isRemembered(state: BookState): boolean {
    return state === this.lastRemembered;
  }

  private lastRemembered: BookState | null = null;

  resetBookState(): void {
    this.bookStateSubject.next({
      books: null,
      loaded: true,
      error: null,
    });
  }
}

