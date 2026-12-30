import {Component, inject, OnDestroy, OnInit} from '@angular/core';
import {CommonModule} from '@angular/common';
import {Router} from '@angular/router';
import {BaseChartDirective} from 'ng2-charts';
import {BehaviorSubject, EMPTY, Observable, Subject} from 'rxjs';
import {catchError, filter, first, switchMap, takeUntil} from 'rxjs/operators';
import {ChartConfiguration, ChartData, ChartEvent} from 'chart.js';
import {LibraryFilterService} from '../../service/library-filter.service';
import {StatsBooksService} from '../../../../service/stats-books.service';
import {BookState} from '../../../../../book/model/state/book-state.model';
import {Book} from '../../../../../book/model/book.model';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';

interface ScoreStats {
  range: string;
  count: number;
  percentage: number;
  color: string;
  /** The book browser's match score filter values that make up this band. */
  filterIds: number[];
}

type ScoreChartData = ChartData<'doughnut', number[], string>;

const SCORE_RANGE_KEYS = ['excellent', 'good', 'fair', 'poor', 'veryPoor'] as const;

/**
 * Each band runs from its min up to, not including, its max, so a score such as 69.5 has a band.
 * The bands are made of the book browser's match score filter bands (MATCH_SCORE_RANGES), so the
 * books a band opens are the books it counts.
 */
const SCORE_RANGE_DEFS: { key: typeof SCORE_RANGE_KEYS[number]; min: number; max: number; color: string; filterIds: number[] }[] = [
  {key: 'excellent', min: 90, max: Infinity, color: '#16A34A', filterIds: [0, 1]},
  {key: 'good', min: 70, max: 90, color: '#22C55E', filterIds: [2, 3]},
  {key: 'fair', min: 50, max: 70, color: '#F59E0B', filterIds: [4]},
  {key: 'poor', min: 30, max: 50, color: '#F97316', filterIds: [5]},
  {key: 'veryPoor', min: 0, max: 30, color: '#DC2626', filterIds: [6]}
];

@Component({
  selector: 'app-metadata-score-chart',
  standalone: true,
  imports: [CommonModule, BaseChartDirective, TranslocoDirective],
  templateUrl: './metadata-score-chart.component.html',
  styleUrls: ['./metadata-score-chart.component.scss']
})
export class MetadataScoreChartComponent implements OnInit, OnDestroy {
  private readonly statsBooks = inject(StatsBooksService);
  private readonly libraryFilterService = inject(LibraryFilterService);
  private readonly t = inject(TranslocoService);
  private readonly router = inject(Router);
  private readonly destroy$ = new Subject<void>();

  public readonly chartType = 'doughnut' as const;
  public scoreStats: ScoreStats[] = [];
  public totalBooks = 0;
  public averageScore = 0;

  public readonly chartOptions: ChartConfiguration<'doughnut'>['options'] = {
    responsive: true,
    maintainAspectRatio: false,
    cutout: '60%',
    layout: {
      padding: {top: 10, bottom: 10}
    },
    // A band, on the chart or in its legend, opens the book browser with that band's books.
    onClick: (_event, elements) => {
      if (elements.length > 0) this.openBand(elements[0].index);
    },
    onHover: (event, elements) => setPointer(event, elements.length > 0),
    plugins: {
      legend: {
        display: true,
        position: 'right',
        onClick: (_event, item) => {
          if (item.index != null) this.openBand(item.index);
        },
        onHover: event => setPointer(event, true),
        onLeave: event => setPointer(event, false),
        labels: {
          color: '#ffffff',
          font: {
            family: "'Inter', sans-serif",
            size: 11
          },
          usePointStyle: true,
          pointStyle: 'circle',
          padding: 12,
          boxWidth: 8
        }
      },
      tooltip: {
        enabled: true,
        backgroundColor: 'rgba(0, 0, 0, 0.95)',
        titleColor: '#ffffff',
        bodyColor: '#ffffff',
        borderColor: '#16A34A',
        borderWidth: 2,
        cornerRadius: 8,
        padding: 12,
        titleFont: {size: 13, weight: 'bold'},
        bodyFont: {size: 11},
        callbacks: {
          label: (context) => {
            const value = context.parsed;
            const total = context.dataset.data.reduce((a: number, b: number) => a + b, 0);
            const percentage = ((value / total) * 100).toFixed(1);
            return this.t.translate('statsLibrary.metadataScore.tooltipLabel', {value, percentage});
          }
        }
      },
      datalabels: {
        display: false
      }
    }
  };

  private readonly chartDataSubject = new BehaviorSubject<ScoreChartData>({
    labels: [],
    datasets: []
  });

  public readonly chartData$: Observable<ScoreChartData> = this.chartDataSubject.asObservable();

  ngOnInit(): void {
    this.statsBooks.bookState$
      .pipe(
        filter(state => state.loaded),
        first(),
        switchMap(() =>
          this.libraryFilterService.selectedLibrary$.pipe(
            takeUntil(this.destroy$)
          )
        ),
        catchError((error) => {
          console.error('Error processing metadata score data:', error);
          return EMPTY;
        })
      )
      .subscribe(() => {
        this.calculateAndUpdateChart();
      });
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  private calculateAndUpdateChart(): void {
    const currentState = this.statsBooks.getCurrentBookState();
    const selectedLibraryId = this.libraryFilterService.getCurrentSelectedLibrary();

    if (!this.isValidBookState(currentState)) {
      this.chartDataSubject.next({labels: [], datasets: []});
      this.scoreStats = [];
      this.totalBooks = 0;
      this.averageScore = 0;
      return;
    }

    const filteredBooks = this.filterBooksByLibrary(currentState.books!, selectedLibraryId);
    const booksWithScore = filteredBooks.filter(b => b.metadataMatchScore != null && b.metadataMatchScore >= 0);

    this.totalBooks = booksWithScore.length;

    if (booksWithScore.length === 0) {
      this.chartDataSubject.next({labels: [], datasets: []});
      this.scoreStats = [];
      this.averageScore = 0;
      return;
    }

    const stats = this.calculateScoreStats(booksWithScore);
    this.scoreStats = stats;
    this.averageScore = this.calculateAverageScore(booksWithScore);
    this.updateChartData(stats);
  }

  private isValidBookState(state: unknown): state is BookState {
    return (
      typeof state === 'object' &&
      state !== null &&
      'loaded' in state &&
      typeof (state as { loaded: boolean }).loaded === 'boolean' &&
      'books' in state &&
      Array.isArray((state as { books: unknown }).books) &&
      (state as { books: Book[] }).books.length > 0
    );
  }

  private filterBooksByLibrary(books: Book[], selectedLibraryId: number | null): Book[] {
    return selectedLibraryId
      ? books.filter(book => book.libraryId === selectedLibraryId)
      : books;
  }

  private calculateScoreStats(books: Book[]): ScoreStats[] {
    const rangeCounts = new Map<string, { count: number, color: string }>();

    SCORE_RANGE_DEFS.forEach(range => {
      rangeCounts.set(range.key, {count: 0, color: range.color});
    });

    books.forEach(book => {
      const score = book.metadataMatchScore!;
      for (const range of SCORE_RANGE_DEFS) {
        if (score >= range.min && score < range.max) {
          const data = rangeCounts.get(range.key)!;
          data.count++;
          break;
        }
      }
    });

    const total = books.length;
    return SCORE_RANGE_DEFS
      .map(range => {
        const data = rangeCounts.get(range.key)!;
        return {
          range: this.t.translate(`statsLibrary.metadataScore.${range.key}`),
          count: data.count,
          percentage: (data.count / total) * 100,
          color: data.color,
          filterIds: range.filterIds
        };
      })
      .filter(stat => stat.count > 0);
  }

  /** The book browser, in the library picked here if there is one, showing one band's books. */
  openBand(index: number): void {
    const band = this.scoreStats[index];
    if (!band) return;
    const libraryId = this.libraryFilterService.getCurrentSelectedLibrary();
    this.router.navigate([libraryId ? `/library/${libraryId}/books` : '/all-books'], {
      queryParams: {filter: `matchScore:${band.filterIds.join('|')}`, sidebar: true}
    });
  }

  private calculateAverageScore(books: Book[]): number {
    const total = books.reduce((sum, book) => sum + (book.metadataMatchScore || 0), 0);
    return Math.round(total / books.length);
  }

  private updateChartData(stats: ScoreStats[]): void {
    const labels = stats.map(s => s.range);
    const data = stats.map(s => s.count);
    const colors = stats.map(s => s.color);

    this.chartDataSubject.next({
      labels,
      datasets: [{
        data,
        backgroundColor: colors,
        borderColor: colors.map(() => 'rgba(255, 255, 255, 0.2)'),
        borderWidth: 2,
        hoverBorderColor: '#ffffff',
        hoverBorderWidth: 3
      }]
    });
  }
}

function setPointer(event: ChartEvent, pointer: boolean): void {
  const target = event.native?.target;
  if (target instanceof HTMLElement) target.style.cursor = pointer ? 'pointer' : 'default';
}
