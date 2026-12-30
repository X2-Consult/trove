import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {provideHttpClient} from '@angular/common/http';
import {HttpTestingController, provideHttpClientTesting} from '@angular/common/http/testing';
import {BehaviorSubject, Subject} from 'rxjs';
import {StatsBooksService} from './stats-books.service';
import {BookService} from '../../book/service/book.service';
import {LibraryPagingService} from '../../book/service/library-paging.service';
import {Book} from '../../book/model/book.model';
import {BookState} from '../../book/model/state/book-state.model';

const book = (id: number) => ({id, libraryId: 1} as Book);

describe('StatsBooksService', () => {
  let paged: boolean;
  let settings: Subject<boolean>;
  let http: HttpTestingController;
  let service: StatsBooksService;
  const fullState = new BehaviorSubject<BookState>({books: [book(9)], loaded: true, error: null});

  beforeEach(() => {
    paged = true;
    settings = new Subject<boolean>();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        {provide: LibraryPagingService, useValue: {isEnabled: vi.fn(() => paged), enabled$: settings}},
        {provide: BookService, useValue: {bookState$: fullState.asObservable(), getCurrentBookState: () => fullState.value}}
      ]
    });
    http = TestBed.inject(HttpTestingController);
    service = TestBed.inject(StatsBooksService);
  });

  afterEach(() => http.verify());

  const settingsArrive = () => settings.next(paged);

  it('paged: loads the stats list when a stats page opens, for its charts to share', () => {
    const seen: BookState[] = [];
    service.refresh();
    service.bookState$.subscribe(state => seen.push(state));
    service.bookState$.subscribe(() => undefined);
    settingsArrive();

    http.expectOne(req => req.url.endsWith('/api/v1/books/stats-list')).flush([book(1), book(2)]);

    expect(seen.map(s => s.loaded)).toEqual([false, true]);
    expect(service.getCurrentBookState().books?.map(b => b.id)).toEqual([1, 2]);
  });

  it('paged: opening a stats page again loads the list again', () => {
    service.refresh();
    settingsArrive();
    http.expectOne(req => req.url.endsWith('/stats-list')).flush([book(1)]);
    service.refresh();
    settingsArrive();
    expect(service.getCurrentBookState().loaded).toBe(false);
    http.expectOne(req => req.url.endsWith('/stats-list')).flush([book(1), book(3)]);
    expect(service.getCurrentBookState().books?.map(b => b.id)).toEqual([1, 3]);
  });

  it('paged: a failed load is a loaded state with no books, so the charts show nothing', () => {
    service.refresh();
    settingsArrive();
    http.expectOne(req => req.url.endsWith('/stats-list')).flush('no', {status: 500, statusText: 'Server Error'});
    const state = service.getCurrentBookState();
    expect(state.loaded).toBe(true);
    expect(state.books).toBeNull();
    expect(state.error).toBeTruthy();
  });

  it('not paged: the whole library, as before, with no extra request', () => {
    paged = false;
    service.refresh();
    let state: BookState | undefined;
    service.bookState$.subscribe(s => state = s);
    // Until the settings arrive the library counts as paged, so nothing is chosen or loaded yet.
    expect(state).toBeUndefined();
    http.expectNone(req => req.url.endsWith('/stats-list'));
    settingsArrive();
    expect(state?.books?.map(b => b.id)).toEqual([9]);
    expect(service.getCurrentBookState().books?.map(b => b.id)).toEqual([9]);
  });
});
