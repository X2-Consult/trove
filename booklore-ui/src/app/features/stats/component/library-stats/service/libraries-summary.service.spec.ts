import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {BehaviorSubject, firstValueFrom} from 'rxjs';
import {LibrariesSummaryService} from './libraries-summary.service';
import {LibraryFilterService} from './library-filter.service';
import {StatsBooksService} from '../../../service/stats-books.service';
import {Book} from '../../../../book/model/book.model';
import {BookState} from '../../../../book/model/state/book-state.model';

const book = (id: number, libraryId: number, fileSizeKb?: number) =>
  ({id, libraryId, primaryFile: fileSizeKb === undefined ? undefined : {id, bookId: id, fileSizeKb}} as Book);

describe('LibrariesSummaryService', () => {
  let state: BehaviorSubject<BookState>;
  let library: BehaviorSubject<number | null>;
  let service: LibrariesSummaryService;

  beforeEach(() => {
    state = new BehaviorSubject<BookState>({books: null, loaded: false, error: null});
    library = new BehaviorSubject<number | null>(null);
    TestBed.configureTestingModule({
      providers: [
        {provide: StatsBooksService, useValue: {bookState$: state.asObservable()}},
        {provide: LibraryFilterService, useValue: {selectedLibrary$: library.asObservable()}}
      ]
    });
    service = TestBed.inject(LibrariesSummaryService);
  });

  it('adds up the size of each book\'s main file', async () => {
    // 2 GB, 512 MB and a book with no file (a physical book).
    state.next({books: [book(1, 1, 2 * 1024 * 1024), book(2, 1, 512 * 1024), book(3, 2)], loaded: true, error: null});

    expect((await firstValueFrom(service.getBooksSummary())).totalSizeKb).toBe(2.5 * 1024 * 1024);
    expect(await firstValueFrom(service.getFormattedSize())).toBe('2.50 GB');
  });

  it('counts only the chosen library\'s books', async () => {
    state.next({books: [book(1, 1, 2048), book(2, 2, 300)], loaded: true, error: null});
    library.next(2);

    expect(await firstValueFrom(service.getFormattedSize())).toBe('300 KB');
  });

  it('shows 0 KB while the books load', async () => {
    expect(await firstValueFrom(service.getFormattedSize())).toBe('0 KB');
  });
});
