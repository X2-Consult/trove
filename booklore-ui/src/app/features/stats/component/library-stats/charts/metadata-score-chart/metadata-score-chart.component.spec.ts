import {beforeEach, describe, expect, it, vi} from 'vitest';
// The app registers this plugin in main.ts; its types add the chart's `datalabels` option.
import type {} from 'chartjs-plugin-datalabels';
import {TestBed} from '@angular/core/testing';
import {Router} from '@angular/router';
import {TranslocoService} from '@jsverse/transloco';
import {BehaviorSubject} from 'rxjs';
import {MetadataScoreChartComponent} from './metadata-score-chart.component';
import {StatsBooksService} from '../../../../service/stats-books.service';
import {LibraryFilterService} from '../../service/library-filter.service';
import {Book} from '../../../../../book/model/book.model';
import {BookState} from '../../../../../book/model/state/book-state.model';
import {MATCH_SCORE_RANGES} from '../../../../../book/components/book-browser/book-filter/book-filter.config';

const book = (id: number, metadataMatchScore: number | undefined, libraryId = 1) => ({id, libraryId, metadataMatchScore} as Book);

describe('MetadataScoreChartComponent', () => {
  let navigate: ReturnType<typeof vi.fn>;
  let selectedLibrary: number | null;
  let state: BookState;

  const create = () => {
    const component = TestBed.runInInjectionContext(() => new MetadataScoreChartComponent());
    component.ngOnInit();
    return component;
  };

  beforeEach(() => {
    navigate = vi.fn();
    selectedLibrary = null;
    state = {loaded: true, error: null, books: []};
    TestBed.configureTestingModule({
      providers: [
        {provide: StatsBooksService, useValue: {bookState$: new BehaviorSubject({loaded: true}), getCurrentBookState: () => state}},
        {provide: LibraryFilterService, useValue: {
          selectedLibrary$: new BehaviorSubject<number | null>(null),
          getCurrentSelectedLibrary: () => selectedLibrary
        }},
        {provide: TranslocoService, useValue: {translate: (key: string) => key.split('.').pop()}},
        {provide: Router, useValue: {navigate}}
      ]
    });
  });

  it('counts every scored book in one band, scores between whole numbers included', () => {
    state.books = [book(1, 95), book(2, 90), book(3, 89.5), book(4, 70), book(5, 69.5), book(6, 49.9),
      book(7, 30), book(8, 29.9), book(9, 0), book(10, undefined)];
    const chart = create();

    expect(chart.totalBooks).toBe(9);
    expect(chart.scoreStats.map(s => [s.range, s.count])).toEqual([
      ['excellent', 2], ['good', 2], ['fair', 1], ['poor', 2], ['veryPoor', 2]
    ]);
    expect(chart.scoreStats.reduce((sum, s) => sum + s.count, 0)).toBe(chart.totalBooks);
  });

  it('each band covers exactly the book browser filter bands it opens', () => {
    state.books = Array.from({length: 1001}, (_, i) => book(i + 1, i / 10));
    const chart = create();
    for (const band of chart.scoreStats) {
      const ranges = band.filterIds.map(id => MATCH_SCORE_RANGES.find(r => r.id === id)!);
      const inFilter = state.books!.filter(b => ranges.some(r => b.metadataMatchScore! / 100 >= r.min && b.metadataMatchScore! / 100 < r.max));
      expect(inFilter.length).toBe(band.count);
    }
  });

  it('a band opens the book browser with its books', () => {
    state.books = [book(1, 95), book(2, 40)];
    const chart = create();

    chart.openBand(0);
    expect(navigate).toHaveBeenLastCalledWith(['/all-books'], {queryParams: {filter: 'matchScore:0|1', sidebar: true}});

    // Bands with no books aren't shown, so the second shown band is Poor.
    chart.openBand(1);
    expect(navigate).toHaveBeenLastCalledWith(['/all-books'], {queryParams: {filter: 'matchScore:5', sidebar: true}});
  });

  it('with a library picked, opens that library', () => {
    selectedLibrary = 2;
    state.books = [book(1, 20, 2), book(2, 95, 3)];
    const chart = create();

    expect(chart.scoreStats.map(s => s.range)).toEqual(['veryPoor']);
    chart.openBand(0);
    expect(navigate).toHaveBeenLastCalledWith(['/library/2/books'], {queryParams: {filter: 'matchScore:6', sidebar: true}});
  });
});
