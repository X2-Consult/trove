import {inject, Injectable} from '@angular/core';
import {BehaviorSubject, merge, Observable, Subject} from 'rxjs';
import {debounceTime, distinctUntilChanged, filter, map, skip, switchMap} from 'rxjs/operators';
import {BookCounts} from '../model/browse.model';
import {BookBrowseService} from './book-browse.service';
import {BookStateService} from './book-state.service';
import {AuthService} from '../../../shared/service/auth.service';
import {LibraryService} from './library.service';
import {ShelfService} from './shelf.service';
import {MagicShelfService} from '../../magic-shelf/service/magic-shelf.service';

/**
 * The sidebar's book counts from the server. They're reloaded a moment after a book, shelf or
 * library changes, a burst of changes costing one request, and only while something shows them;
 * a change while nothing does is caught up when something next does.
 */
@Injectable({providedIn: 'root'})
export class BookCountsService {
  private readonly browse = inject(BookBrowseService);
  private readonly bookState = inject(BookStateService);
  private readonly authService = inject(AuthService);
  private readonly libraryService = inject(LibraryService);
  private readonly shelfService = inject(ShelfService);
  private readonly magicShelfService = inject(MagicShelfService);
  private readonly countsSubject = new BehaviorSubject<BookCounts | null>(null);
  private readonly refreshRequests = new Subject<void>();
  private watchers = 0;
  private stale = true;
  private started = false;

  readonly counts$: Observable<BookCounts> = new Observable<BookCounts | null>(subscriber => {
    this.watchers++;
    this.start();
    if (this.stale) this.load();
    const subscription = this.countsSubject.subscribe(subscriber);
    return () => {
      this.watchers--;
      subscription.unsubscribe();
    };
  }).pipe(filter((counts): counts is BookCounts => counts !== null));

  readonly allBooks$ = this.counts$.pipe(map(counts => counts.allBooks), distinctUntilChanged());
  readonly unshelved$ = this.counts$.pipe(map(counts => counts.unshelved), distinctUntilChanged());
  readonly series$ = this.counts$.pipe(map(counts => counts.series), distinctUntilChanged());

  library$(id: number): Observable<number> {
    return this.counts$.pipe(map(counts => counts.libraries[id] ?? 0), distinctUntilChanged());
  }

  /** Null for a shelf that isn't the user's own: a shared shelf comes with its own count. */
  shelf$(id: number): Observable<number | null> {
    return this.counts$.pipe(map(counts => counts.shelves[id] ?? null), distinctUntilChanged());
  }

  magicShelf$(id: number): Observable<number> {
    return this.counts$.pipe(map(counts => counts.magicShelves[id] ?? 0), distinctUntilChanged());
  }

  /** Reload the counts shortly. Calls close together are merged into one request. */
  refreshSoon(): void {
    if (this.watchers > 0) {
      this.refreshRequests.next();
    } else {
      this.stale = true;
    }
  }

  /** Starts listening for changes, the first time the counts are shown. */
  private start(): void {
    if (this.started) return;
    this.started = true;

    this.refreshRequests.pipe(
      debounceTime(1500),
      switchMap(() => this.browse.counts())
    ).subscribe({next: counts => this.countsSubject.next(counts), error: () => this.stale = true});

    // A book added, removed, shelved, read or rated; not the books a page has just loaded.
    const bookChanges = this.bookState.bookState$.pipe(skip(1), filter(state => !this.bookState.isRemembered(state)));
    // A library, shelf or magic shelf added, removed or changed, once each list has loaded.
    const libraryChanges = this.libraryService.libraryState$.pipe(filter(s => s.loaded), map(s => s.libraries), distinctUntilChanged(), skip(1));
    const shelfChanges = this.shelfService.shelfState$.pipe(filter(s => s.loaded), map(s => s.shelves), distinctUntilChanged(), skip(1));
    const magicShelfChanges = this.magicShelfService.shelvesState$.pipe(filter(s => s.loaded), map(s => s.shelves), distinctUntilChanged(), skip(1));
    merge(bookChanges, libraryChanges, shelfChanges, magicShelfChanges).subscribe(() => this.refreshSoon());

    // A different user has different counts.
    this.authService.token$.pipe(distinctUntilChanged(), skip(1)).subscribe(token => {
      this.countsSubject.next(null);
      this.stale = true;
      if (token && this.watchers > 0) this.load();
    });
  }

  private load(): void {
    this.stale = false;
    this.browse.counts().subscribe({
      next: counts => this.countsSubject.next(counts),
      error: () => this.stale = true
    });
  }
}
