import {Component, DestroyRef, HostListener, inject, OnInit} from '@angular/core';
import {takeUntilDestroyed} from '@angular/core/rxjs-interop';
import {AsyncPipe, NgStyle} from '@angular/common';
import {FormsModule} from '@angular/forms';
import {combineLatest, Observable, BehaviorSubject, Subscription} from 'rxjs';
import {debounceTime, distinctUntilChanged, map, switchMap} from 'rxjs/operators';
import {ProgressSpinner} from 'primeng/progressspinner';
import {InputText} from 'primeng/inputtext';
import {Select} from 'primeng/select';
import {Slider} from 'primeng/slider';
import {Popover} from 'primeng/popover';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {VirtualScrollerModule} from '@iharbeck/ngx-virtual-scroller';
import {SeriesDataService} from '../../service/series-data.service';
import {SeriesBrowseService, SeriesQuery} from '../../service/series-browse.service';
import {LibraryPagingService} from '../../../book/service/library-paging.service';
import {SeriesSummary} from '../../model/series.model';
import {SeriesCardComponent} from '../series-card/series-card.component';
import {ReadStatus} from '../../../book/model/book.model';
import {PageTitleService} from '../../../../shared/service/page-title.service';
import {SeriesScalePreferenceService} from '../../service/series-scale-preference.service';
import {Router} from '@angular/router';
import {IPageInfo} from '@iharbeck/ngx-virtual-scroller';

interface FilterOption {
  label: string;
  value: string;
}

interface SortOption {
  label: string;
  value: string;
}

@Component({
  selector: 'app-series-browser',
  standalone: true,
  templateUrl: './series-browser.component.html',
  styleUrls: ['./series-browser.component.scss'],
  imports: [
    AsyncPipe,
    NgStyle,
    FormsModule,
    ProgressSpinner,
    InputText,
    Select,
    Slider,
    Popover,
    TranslocoDirective,
    SeriesCardComponent,
    VirtualScrollerModule
  ]
})
export class SeriesBrowserComponent implements OnInit {

  private static readonly BASE_WIDTH = 230;
  private static readonly BASE_HEIGHT = 285;
  private static readonly MOBILE_BASE_WIDTH = 180;
  private static readonly MOBILE_BASE_HEIGHT = 250;

  /** Series per request when the library is paged; more load as the grid scrolls near the end. */
  static readonly PAGE_SIZE = 60;

  private seriesDataService = inject(SeriesDataService);
  private seriesBrowse = inject(SeriesBrowseService);
  private libraryPaging = inject(LibraryPagingService);
  private destroyRef = inject(DestroyRef);
  private pageTitle = inject(PageTitleService);
  private t = inject(TranslocoService);
  private router = inject(Router);
  protected seriesScaleService = inject(SeriesScalePreferenceService);

  // Paged on the server: the series loaded so far for the current search, filter and sort.
  private paged = false;
  private pagedSeries$ = new BehaviorSubject<SeriesSummary[]>([]);
  private pagedQuery: SeriesQuery | null = null;
  private pagedTotal = 0;
  private pageRequest: Subscription | null = null;

  screenWidth = window.innerWidth;

  @HostListener('window:resize')
  onResize(): void {
    this.screenWidth = window.innerWidth;
  }

  get isMobile(): boolean {
    return this.screenWidth <= 767;
  }

  get cardWidth(): number {
    const base = this.isMobile
      ? SeriesBrowserComponent.MOBILE_BASE_WIDTH
      : SeriesBrowserComponent.BASE_WIDTH;
    return Math.round(base * this.seriesScaleService.scaleFactor);
  }

  get cardHeight(): number {
    const base = this.isMobile
      ? SeriesBrowserComponent.MOBILE_BASE_HEIGHT
      : SeriesBrowserComponent.BASE_HEIGHT;
    return Math.round(base * this.seriesScaleService.scaleFactor);
  }

  get gridColumnMinWidth(): string {
    return `${this.cardWidth}px`;
  }

  // Search and filter state
  searchTerm$ = new BehaviorSubject<string>('');
  statusFilter$ = new BehaviorSubject<string>('all');
  sortBy$ = new BehaviorSubject<string>('name-asc');

  filterOptions: FilterOption[] = [];
  sortOptions: SortOption[] = [];

  /** The grid's series, searched, filtered and sorted; null until the first are ready. */
  filteredSeries$ = new BehaviorSubject<SeriesSummary[] | null>(null);

  ngOnInit(): void {
    this.pageTitle.setPageTitle(this.t.translate('seriesBrowser.pageTitle'));

    this.filterOptions = [
      {label: this.t.translate('seriesBrowser.filters.all'), value: 'all'},
      {label: this.t.translate('seriesBrowser.filters.notStarted'), value: 'not-started'},
      {label: this.t.translate('seriesBrowser.filters.inProgress'), value: 'in-progress'},
      {label: this.t.translate('seriesBrowser.filters.completed'), value: 'completed'},
      {label: this.t.translate('seriesBrowser.filters.abandoned'), value: 'abandoned'}
    ];

    this.sortOptions = [
      {label: this.t.translate('seriesBrowser.sort.nameAsc'), value: 'name-asc'},
      {label: this.t.translate('seriesBrowser.sort.nameDesc'), value: 'name-desc'},
      {label: this.t.translate('seriesBrowser.sort.bookCount'), value: 'book-count'},
      {label: this.t.translate('seriesBrowser.sort.progress'), value: 'progress'},
      {label: this.t.translate('seriesBrowser.sort.recentlyRead'), value: 'recently-read'},
      {label: this.t.translate('seriesBrowser.sort.recentlyAdded'), value: 'recently-added'}
    ];

    this.libraryPaging.enabled$.pipe(
      switchMap(paged => {
        this.paged = paged;
        return paged ? this.serverSeries() : this.loadedSeries();
      }),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(series => this.filteredSeries$.next(series));
  }

  /** Searched, filtered and sorted on the server, a page at a time. */
  private serverSeries(): Observable<SeriesSummary[]> {
    return new Observable<SeriesSummary[]>(subscriber => {
      const queries = combineLatest([
        this.searchTerm$.pipe(debounceTime(250), map(search => search.trim()), distinctUntilChanged()),
        this.statusFilter$,
        this.sortBy$
      ]).subscribe(([search, status, sort]) => this.loadFirstPage({search, status, sort}));
      const series = this.pagedSeries$.subscribe(subscriber);
      return () => {
        queries.unsubscribe();
        series.unsubscribe();
        this.pageRequest?.unsubscribe();
        this.pageRequest = null;
        this.pagedQuery = null;
      };
    });
  }

  private loadFirstPage(query: SeriesQuery): void {
    this.pagedQuery = query;
    this.pageRequest?.unsubscribe();
    this.pageRequest = this.seriesBrowse.page(query, 0, SeriesBrowserComponent.PAGE_SIZE).subscribe(result => {
      this.pageRequest = null;
      this.pagedTotal = result.total;
      this.pagedSeries$.next(result.series);
    });
  }

  /** Loads the next page when the grid shows the last loaded series. */
  onScrollEnd(event: IPageInfo): void {
    const loaded = this.pagedSeries$.value;
    if (!this.paged || this.pageRequest || !this.pagedQuery || loaded.length >= this.pagedTotal) return;
    if (event.endIndex < loaded.length - 12) return;
    const query = this.pagedQuery;
    const page = Math.floor(loaded.length / SeriesBrowserComponent.PAGE_SIZE);
    this.pageRequest = this.seriesBrowse.page(query, page, SeriesBrowserComponent.PAGE_SIZE).subscribe(result => {
      this.pageRequest = null;
      if (query !== this.pagedQuery) return;
      this.pagedTotal = result.total;
      const known = new Set(this.pagedSeries$.value.map(series => series.key));
      this.pagedSeries$.next([...this.pagedSeries$.value, ...result.series.filter(series => !known.has(series.key))]);
    });
  }

  /** Worked out from the whole library, loaded in the browser. */
  private loadedSeries(): Observable<SeriesSummary[]> {
    return combineLatest([
      this.seriesDataService.allSeries$,
      this.searchTerm$,
      this.statusFilter$,
      this.sortBy$
    ]).pipe(
      map(([allSeries, search, statusFilter, sortBy]) => {
        let result = allSeries;

        if (search.trim()) {
          const term = search.trim().toLowerCase();
          result = result.filter(s =>
            s.seriesName.toLowerCase().includes(term) ||
            s.authors.some(a => a.toLowerCase().includes(term))
          );
        }

        result = this.applyStatusFilter(result, statusFilter);
        result = this.applySort(result, sortBy);

        return result;
      })
    );
  }

  onSearchChange(value: string): void {
    this.searchTerm$.next(value);
  }

  onStatusFilterChange(value: string): void {
    this.statusFilter$.next(value);
  }

  onSortChange(value: string): void {
    this.sortBy$.next(value);
  }

  updateScale(): void {
    this.seriesScaleService.setScale(this.seriesScaleService.scaleFactor);
  }

  navigateToSeries(series: SeriesSummary): void {
    // When paged, a book of the series too, which finds it even if the page groups the books differently.
    const book = this.paged ? series.coverBooks[0]?.id : undefined;
    this.router.navigate(['/series', series.name], {queryParams: book ? {key: series.key, book} : {key: series.key}});
  }

  private applyStatusFilter(series: SeriesSummary[], filterValue: string): SeriesSummary[] {
    switch (filterValue) {
      case 'not-started':
        return series.filter(s => s.seriesStatus === ReadStatus.UNREAD);
      case 'in-progress':
        return series.filter(s =>
          s.seriesStatus === ReadStatus.READING ||
          s.seriesStatus === ReadStatus.PARTIALLY_READ
        );
      case 'completed':
        return series.filter(s => s.seriesStatus === ReadStatus.READ);
      case 'abandoned':
        return series.filter(s =>
          s.seriesStatus === ReadStatus.ABANDONED ||
          s.seriesStatus === ReadStatus.WONT_READ
        );
      default:
        return series;
    }
  }

  private applySort(series: SeriesSummary[], sortBy: string): SeriesSummary[] {
    const sorted = [...series];
    switch (sortBy) {
      case 'name-asc':
        return sorted.sort((a, b) => a.seriesName.localeCompare(b.seriesName));
      case 'name-desc':
        return sorted.sort((a, b) => b.seriesName.localeCompare(a.seriesName));
      case 'book-count':
        return sorted.sort((a, b) => b.bookCount - a.bookCount);
      case 'progress':
        return sorted.sort((a, b) => b.progress - a.progress);
      case 'recently-read':
        return sorted.sort((a, b) => {
          const aTime = a.lastReadTime ? new Date(a.lastReadTime).getTime() : 0;
          const bTime = b.lastReadTime ? new Date(b.lastReadTime).getTime() : 0;
          return bTime - aTime;
        });
      case 'recently-added':
        return sorted.sort((a, b) => {
          const aTime = a.addedOn ? new Date(a.addedOn).getTime() : 0;
          const bTime = b.addedOn ? new Date(b.addedOn).getTime() : 0;
          return bTime - aTime;
        });
      default:
        return sorted;
    }
  }
}
