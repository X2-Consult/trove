import {ChangeDetectionStrategy, ChangeDetectorRef, Component, EventEmitter, inject, Input, OnDestroy, OnInit, Output} from '@angular/core';
import {BehaviorSubject, EMPTY, Observable, of, Subject, takeUntil} from 'rxjs';
import {Library} from '../../../model/library.model';
import {Shelf} from '../../../model/shelf.model';
import {EntityType} from '../book-browser.component';
import {Accordion, AccordionContent, AccordionHeader, AccordionPanel} from 'primeng/accordion';
import {CdkFixedSizeVirtualScroll, CdkVirtualForOf, CdkVirtualScrollViewport} from '@angular/cdk/scrolling';
import {AsyncPipe, NgClass} from '@angular/common';
import {Badge} from 'primeng/badge';
import {FormsModule} from '@angular/forms';
import {SelectButton} from 'primeng/selectbutton';
import {BookFilterMode, DEFAULT_VISIBLE_FILTERS, UserService, VisibleFilterType} from '../../../../settings/user-management/user.service';
import {MagicShelf} from '../../../../magic-shelf/service/magic-shelf.service';
import {Filter, FILTER_LABEL_KEYS, FilterType} from './book-filter.config';
import {BookFilterService} from './book-filter.service';
import {distinctUntilChanged, filter, map, shareReplay, switchMap} from 'rxjs/operators';
import {InputText} from 'primeng/inputtext';
import {BrowseRequest, FacetValues} from '../../../model/browse.model';
import {LibraryPagingService} from '../../../service/library-paging.service';
import {SEARCHABLE_FILTERS} from './facet-filters';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';

type FilterModeOption = { label: string; value: BookFilterMode };

@Component({
  selector: 'app-book-filter',
  templateUrl: './book-filter.component.html',
  styleUrls: ['./book-filter.component.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
  standalone: true,
  imports: [
    Accordion, AccordionPanel, AccordionHeader, AccordionContent,
    CdkVirtualScrollViewport, CdkFixedSizeVirtualScroll, CdkVirtualForOf,
    NgClass, Badge, AsyncPipe, FormsModule, SelectButton, InputText,
    TranslocoDirective
  ]
})
export class BookFilterComponent implements OnInit, OnDestroy {
  @Input() entity$: Observable<Library | Shelf | MagicShelf | null> | undefined;
  @Input() entityType$: Observable<EntityType> | undefined;
  @Input() resetFilter$!: Subject<void>;
  @Input() showFilter = false;
  /** The browser's request when the library is paged on the server; the values then come from there. */
  @Input() browseRequest$: Observable<BrowseRequest | null> | undefined;

  @Output() filterSelected = new EventEmitter<Record<string, unknown> | null>();
  @Output() filterModeChanged = new EventEmitter<BookFilterMode>();

  private readonly filterService = inject(BookFilterService);
  private readonly userService = inject(UserService);
  private readonly t = inject(TranslocoService);
  private readonly libraryPaging = inject(LibraryPagingService);
  private readonly cdr = inject(ChangeDetectorRef);
  private readonly destroy$ = new Subject<void>();

  /** The values come from the server (the library is paged). */
  serverMode = false;
  /** Server mode: the filters with any values, so a closed panel still shows. */
  withValues: ReadonlySet<FilterType> = new Set();
  /** Server mode: each open filter's last answer, for "more values" and the year range. */
  facetInfo: Partial<Record<FilterType, FacetValues>> = {};
  filterSearch: Partial<Record<FilterType, string>> = {};
  private readonly filterSearch$ = new BehaviorSubject<Partial<Record<FilterType, string>>>({});
  private readonly expandedTypes$ = new BehaviorSubject<ReadonlySet<FilterType>>(new Set());
  yearFrom: number | null = null;
  yearTo: number | null = null;

  private readonly activeFilters$ = new BehaviorSubject<Record<string, unknown[]> | null>(null);
  private readonly filterMode$ = new BehaviorSubject<BookFilterMode>('and');

  activeFilters: Record<string, unknown[]> = {};
  filterStreams: Record<FilterType, Observable<Filter[]>> = {} as Record<FilterType, Observable<Filter[]>>;
  filterTypes: FilterType[] = [];
  visibleFilterTypes: FilterType[] = [];
  expandedPanels: number[] = [0];
  truncatedFilters: Record<string, boolean> = {};

  private _selectedFilterMode: BookFilterMode = 'and';
  private _visibleFilters: VisibleFilterType[] = [...DEFAULT_VISIBLE_FILTERS];

  readonly filterLabelKeys = FILTER_LABEL_KEYS;

  getFilterLabel(type: FilterType): string {
    const key = this.filterLabelKeys[type];
    return key ? this.t.translate(key) : type;
  }
  readonly filterModeOptions: FilterModeOption[] = [
    {label: 'AND', value: 'and'},
    {label: 'OR', value: 'or'},
    {label: 'NOT', value: 'not'},
    {label: '1', value: 'single'}
  ];

  get selectedFilterMode(): BookFilterMode {
    return this._selectedFilterMode;
  }

  set selectedFilterMode(mode: BookFilterMode) {
    if (mode === this._selectedFilterMode) return;
    this._selectedFilterMode = mode;
    this.filterMode$.next(mode);
    this.filterModeChanged.emit(mode);
    this.emitFilters();
  }

  ngOnInit(): void {
    this.subscribeToUserSettings();
    this.initializeFilterStreams();
    this.subscribeToReset();
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
  }

  handleFilterClick(filterType: string, value: unknown): void {
    this._selectedFilterMode === 'single'
      ? this.handleSingleMode(filterType, value)
      : this.handleMultiMode(filterType, value);
    this.emitFilters();
  }

  setFilters(filters: Record<string, unknown>): void {
    this.activeFilters = {};
    for (const [key, value] of Object.entries(filters)) {
      const values = Array.isArray(value) ? value : [value];
      this.activeFilters[key] = values.map(v => this.filterService.processFilterValue(key, v));
    }
    this.showYearRange();
    this.emitFilters();
  }

  clearActiveFilter(): void {
    this.activeFilters = {};
    this.expandedPanels = [0];
    this.publishExpanded();
    this.clearSearches();
    this.showYearRange();
    this.activeFilters$.next(null);
    this.filterSelected.emit(null);
  }

  onExpandedPanelsChange(value: string | number | string[] | number[] | null | undefined): void {
    if (Array.isArray(value)) {
      this.expandedPanels = value.map(Number);
      this.publishExpanded();
    }
  }

  /** Server mode: whether a filter has more values than were listed (it lists 100). */
  hasMoreValues(type: FilterType): boolean {
    return this.serverMode && !!this.facetInfo[type]?.hasMore && !this.filterSearch[type];
  }

  /** Server mode: a search box for a filter of names with more values than fit in the list. */
  showSearchBox(type: FilterType): boolean {
    return this.serverMode && SEARCHABLE_FILTERS.has(type) && (!!this.facetInfo[type]?.hasMore || !!this.filterSearch[type]);
  }

  /** Server mode: a closed panel shows when the filter has values, as an open one does. */
  showPanel(type: FilterType, filters: Filter[]): boolean {
    if (filters.length > 0) return true;
    return this.serverMode && (this.withValues.has(type) || !!this.filterSearch[type] || !!this.activeFilters[type]?.length);
  }

  onFilterSearch(type: FilterType, text: string): void {
    this.filterSearch = {...this.filterSearch, [type]: text};
    this.filterSearch$.next(this.filterSearch);
  }

  /** Published year, server mode: from–to, either end left empty for "any". */
  applyYearRange(): void {
    const from = this.yearFrom != null && !Number.isNaN(this.yearFrom) ? Math.trunc(this.yearFrom) : null;
    const to = this.yearTo != null && !Number.isNaN(this.yearTo) ? Math.trunc(this.yearTo) : null;
    const next = {...this.activeFilters};
    if (from == null && to == null) {
      delete next['publishedDate'];
    } else if (from != null && to != null) {
      const [low, high] = from <= to ? [from, to] : [to, from];
      next['publishedDate'] = [low === high ? String(low) : `${low}..${high}`];
    } else {
      next['publishedDate'] = [from != null ? `${from}..*` : `*..${to}`];
    }
    if (JSON.stringify(next['publishedDate'] ?? null) === JSON.stringify(this.activeFilters['publishedDate'] ?? null)) return;
    this.activeFilters = next;
    this.showYearRange();
    this.emitFilters();
  }

  clearYearRange(): void {
    this.yearFrom = null;
    this.yearTo = null;
    this.applyYearRange();
  }

  onFiltersChanged(): void {
    this.updateExpandedPanels();
  }

  getVirtualScrollHeight = (itemCount: number): number => Math.min(itemCount * 28, 440);

  trackByFilterType = (_: number, type: FilterType): string => type;

  trackByFilter = (_: number, f: Filter): unknown => this.getFilterValueId(f);

  getFilterValueId(f: Filter): unknown {
    const value = f.value;
    return typeof value === 'object' && value !== null && 'id' in value
      ? value.id
      : f.value;
  }

  getFilterValueDisplay(f: Filter): string {
    const value = f.value;
    if (typeof value === 'object' && value !== null && 'name' in value) {
      return String(value.name ?? '');
    }
    return String(value ?? '');
  }

  private subscribeToUserSettings(): void {
    this.userService.userState$.pipe(
      filter(state => !!state?.user && state.loaded),
      takeUntil(this.destroy$)
    ).subscribe(state => {
      const settings = state.user!.userSettings;
      this._visibleFilters = settings.visibleFilters ?? [...DEFAULT_VISIBLE_FILTERS];
      this.updateVisibleFilterTypes();
    });
  }

  private initializeFilterStreams(): void {
    const entity$ = this.entity$ ?? of(null);
    const entityType$ = this.entityType$ ?? of(EntityType.ALL_BOOKS);

    // The facets narrow by the view, the filters, the mode and the search; not the sort or page.
    const request$ = (this.browseRequest$ ?? EMPTY).pipe(
      filter((request): request is BrowseRequest => !!request),
      map(request => ({facets: request.facets, facetLogic: request.facetLogic, query: request.query}) as BrowseRequest),
      distinctUntilChanged((a, b) => JSON.stringify(a) === JSON.stringify(b)),
      shareReplay({bufferSize: 1, refCount: true})
    );
    const server = this.browseRequest$ ? {
      request$,
      expanded$: this.expandedTypes$,
      search$: this.filterSearch$,
      answered: (type: FilterType, values: FacetValues | null) => {
        this.facetInfo = {...this.facetInfo, [type]: values ?? undefined};
        this.cdr.markForCheck();
      }
    } : undefined;

    if (server) {
      this.libraryPaging.enabled$.pipe(
        switchMap(paged => {
          this.serverMode = paged;
          this.cdr.markForCheck();
          return paged ? this.filterService.serverFiltersWithValues(request$) : of(new Set<FilterType>());
        }),
        takeUntil(this.destroy$)
      ).subscribe(withValues => {
        this.withValues = withValues;
        this.cdr.markForCheck();
      });
    }

    this.filterStreams = this.filterService.createFilterStreams(
      entity$,
      entityType$,
      this.activeFilters$,
      this.filterMode$,
      server
    );
    this.filterTypes = Object.keys(this.filterStreams) as FilterType[];
    this.updateVisibleFilterTypes();
    this.updateExpandedPanels();
  }

  private updateVisibleFilterTypes(): void {
    this.visibleFilterTypes = this._visibleFilters.filter(
      vf => this.filterTypes.includes(vf as FilterType)
    ) as FilterType[];
    this.publishExpanded();
  }

  private publishExpanded(): void {
    const open = new Set(this.expandedPanels.map(i => this.visibleFilterTypes[i]).filter((type): type is FilterType => !!type));
    const current = this.expandedTypes$.value;
    if (open.size !== current.size || [...open].some(type => !current.has(type))) {
      this.expandedTypes$.next(open);
    }
  }

  private clearSearches(): void {
    if (Object.keys(this.filterSearch).length === 0) return;
    this.filterSearch = {};
    this.filterSearch$.next({});
  }

  /** The year range boxes show the published year filter, however it was set. */
  private showYearRange(): void {
    const value = this.activeFilters['publishedDate']?.[0];
    if (value == null) {
      this.yearFrom = null;
      this.yearTo = null;
      return;
    }
    const text = String(value);
    const separator = text.indexOf('..');
    const year = (part: string) => /^\d+$/.test(part.trim()) ? Number(part.trim()) : null;
    if (separator < 0) {
      this.yearFrom = this.yearTo = year(text);
    } else {
      this.yearFrom = year(text.substring(0, separator));
      this.yearTo = year(text.substring(separator + 2));
    }
  }

  private subscribeToReset(): void {
    this.resetFilter$?.pipe(takeUntil(this.destroy$)).subscribe(() => this.clearActiveFilter());
  }

  private handleSingleMode(filterType: string, value: unknown): void {
    const id = this.extractId(value);
    const current = this.activeFilters[filterType];
    const isSame = current?.length === 1 && this.valuesMatch(current[0], id);

    this.activeFilters = isSame ? {} : {[filterType]: [id]};
  }

  private handleMultiMode(filterType: string, value: unknown): void {
    const id = this.extractId(value);

    if (!this.activeFilters[filterType]) {
      this.activeFilters[filterType] = [];
    }

    const arr = this.activeFilters[filterType];
    const index = arr.findIndex(v => this.valuesMatch(v, id));

    if (index > -1) {
      arr.splice(index, 1);
      if (arr.length === 0) delete this.activeFilters[filterType];
    } else {
      arr.push(id);
    }
  }

  private extractId(value: unknown): unknown {
    return typeof value === 'object' && value !== null && 'id' in value
      ? (value as { id: unknown }).id
      : value;
  }

  private valuesMatch(a: unknown, b: unknown): boolean {
    return a === b || String(a) === String(b);
  }

  private emitFilters(): void {
    const hasFilters = Object.keys(this.activeFilters).length > 0;
    const filtersToEmit = hasFilters ? {...this.activeFilters} : null;
    this.activeFilters$.next(filtersToEmit);
    this.filterSelected.emit(filtersToEmit);
  }

  private updateExpandedPanels(): void {
    const panels = new Set(this.expandedPanels);
    this.visibleFilterTypes.forEach((type, i) => {
      if (this.activeFilters[type]?.length) panels.add(i);
    });
    this.expandedPanels = panels.size > 0 ? [...panels] : [0];
    this.publishExpanded();
  }
}
