import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {SortService} from './sort.service';
import {Book} from '../model/book.model';
import {SortDirection} from '../model/sort.model';
import {BookSorter} from '../components/book-browser/sorting/BookSorter';

const book = (id: number, metadataMatchScore?: number | null): Book =>
  ({id, libraryId: 1, libraryName: 'Library', metadataMatchScore});

describe('SortService: Metadata Score', () => {
  let sort: SortService;
  // Good metadata, unscored, poor metadata, and a score of 0.
  const books = [book(1, 85.5), book(2, null), book(3, 23), book(4, 0)];

  beforeEach(() => {
    TestBed.configureTestingModule({});
    sort = TestBed.inject(SortService);
  });

  const sorted = (direction: SortDirection) =>
    sort.applySort(books, {label: 'Metadata Score', field: 'metadataMatchScore', direction}).map(b => b.id);

  it('puts the weakest metadata first, a score of 0 before any other, and unscored books last', () => {
    expect(sorted(SortDirection.ASCENDING)).toEqual([4, 3, 1, 2]);
  });

  it('is offered in the sort menu, worst first by default', () => {
    const option = new BookSorter(() => undefined).sortOptions.find(o => o.field === 'metadataMatchScore');
    expect(option).toEqual({label: 'Metadata Score', field: 'metadataMatchScore', direction: SortDirection.ASCENDING});
  });
});
