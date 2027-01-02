import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {bookFormatFiles, firstBookFile} from './book-files';
import {Book, BookType} from './book.model';
import {SortDirection} from './sort.model';
import {SortService} from '../service/sort.service';
import {filterBooksByFilters} from '../components/book-browser/filters/sidebar-filter';
import {FILTER_EXTRACTORS} from '../components/book-browser/book-filter/book-filter.config';

// Books as the server sends them: sizes, names and paths only on their files.
const file = (id: number, bookType: BookType, fileSizeKb: number, fileName = `file${id}`) =>
  ({id, bookId: id, bookType, fileSizeKb, fileName, filePath: `/books/${fileName}`});
const book = (id: number, main?: ReturnType<typeof file>, ...others: ReturnType<typeof file>[]): Book =>
  ({id, libraryId: 1, libraryName: 'Library', primaryFile: main, alternativeFormats: others.length ? others : undefined});

describe('book files', () => {
  // The library prefers EPUB, so the EPUB (file 7) is the main file, though the PDF (file 3) came first.
  const twoFormats = book(1, file(7, 'EPUB', 300, 'b.epub'), file(3, 'PDF', 9000, 'a.pdf'));
  const physical = {...book(2), isPhysical: true};

  it('lists the main file, then the other formats', () => {
    expect(bookFormatFiles(twoFormats).map(f => f.id)).toEqual([7, 3]);
    expect(bookFormatFiles(physical)).toEqual([]);
  });

  it('sorts and filters by the first file in ID order, as the server does', () => {
    expect(firstBookFile(twoFormats)?.id).toBe(3);
    expect(firstBookFile(book(3, file(4, 'EPUB', 10)))?.id).toBe(4);
    expect(firstBookFile(physical)).toBeUndefined();
  });

  describe('where the browser sorts and filters', () => {
    const small = book(10, file(10, 'EPUB', 500, 'c.epub'));
    const large = book(11, file(11, 'PDF', 20480, 'a.pdf'));
    const medium = book(12, file(12, 'EPUB', 2048, 'b.epub'));
    const books = [small, physical, large, medium];
    let sort: SortService;

    beforeEach(() => {
      TestBed.configureTestingModule({});
      sort = TestBed.inject(SortService);
    });

    const sorted = (field: string, direction = SortDirection.ASCENDING) =>
      sort.applySort(books, {label: field, field, direction}).map(b => b.id);

    it('sorts by file size, name and path, with no file last', () => {
      expect(sorted('fileSizeKb')).toEqual([10, 12, 11, 2]);
      expect(sorted('fileName')).toEqual([11, 12, 10, 2]);
      expect(sorted('filePath')).toEqual([11, 12, 10, 2]);
    });

    it('filters by file size band', () => {
      // Bands 0 (under 1 MB) and 2 (10–50 MB).
      expect(filterBooksByFilters(books, {fileSize: [0]}, 'or').map(b => b.id)).toEqual([10]);
      expect(filterBooksByFilters(books, {fileSize: [0, 2]}, 'or').map(b => b.id)).toEqual([10, 11]);
      expect(FILTER_EXTRACTORS.fileSize(medium).map(v => v.id)).toEqual([1]);
      expect(FILTER_EXTRACTORS.fileSize(physical)).toEqual([]);
    });
  });
});
