import {Component, inject, OnInit} from '@angular/core';
import {DynamicDialogRef} from 'primeng/dynamicdialog';
import {LibraryService} from '../../../book/service/library.service';
import {merge, Observable, of} from 'rxjs';
import {catchError, debounceTime, filter, map, shareReplay, skip, switchMap} from 'rxjs/operators';
import {Button} from 'primeng/button';
import {AsyncPipe} from '@angular/common';
import {DashboardScrollerComponent} from '../dashboard-scroller/dashboard-scroller.component';
import {BookService} from '../../../book/service/book.service';
import {BookState} from '../../../book/model/state/book-state.model';
import {Book, ReadStatus} from '../../../book/model/book.model';
import {UserService} from '../../../settings/user-management/user.service';
import {ProgressSpinner} from 'primeng/progressspinner';
import {TooltipModule} from 'primeng/tooltip';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {DashboardConfigService} from '../../services/dashboard-config.service';
import {ScrollerConfig, ScrollerType} from '../../models/dashboard-config.model';
import {MagicShelfService} from '../../../magic-shelf/service/magic-shelf.service';
import {BookRuleEvaluatorService} from '../../../magic-shelf/service/book-rule-evaluator.service';
import {GroupRule} from '../../../magic-shelf/component/magic-shelf-component';
import {DialogLauncherService} from '../../../../shared/services/dialog-launcher.service';
import {SortService} from '../../../book/service/sort.service';
import {PageTitleService} from "../../../../shared/service/page-title.service";
import {SortDirection, SortOption} from '../../../book/model/sort.model';
import {LibraryPagingService} from '../../../book/service/library-paging.service';
import {BookBrowseService} from '../../../book/service/book-browse.service';
import {BookStateService} from '../../../book/service/book-state.service';
import {BrowseRequest} from '../../../book/model/browse.model';
import {sortParam} from '../../../book/service/browse-request';

const DEFAULT_MAX_ITEMS = 20;

@Component({
  selector: 'app-main-dashboard',
  templateUrl: './main-dashboard.component.html',
  styleUrls: ['./main-dashboard.component.scss'],
  imports: [
    Button,
    DashboardScrollerComponent,
    AsyncPipe,
    ProgressSpinner,
    TooltipModule,
    TranslocoDirective
  ],
  standalone: true
})
export class MainDashboardComponent implements OnInit {

  private bookService = inject(BookService);
  private dialogLauncher = inject(DialogLauncherService);
  protected userService = inject(UserService);
  private dashboardConfigService = inject(DashboardConfigService);
  private magicShelfService = inject(MagicShelfService);
  private ruleEvaluatorService = inject(BookRuleEvaluatorService);
  private sortService = inject(SortService);
  private pageTitle = inject(PageTitleService);
  private readonly t = inject(TranslocoService);
  private readonly libraryPaging = inject(LibraryPagingService);
  private readonly bookBrowse = inject(BookBrowseService);
  private readonly bookStateService = inject(BookStateService);

  // Paged: each row asks the server for its few books, so the whole library is never loaded here.
  bookState$: Observable<{loaded: boolean}> = this.libraryPaging.enabled$.pipe(
    switchMap(paged => paged ? of({loaded: true}) : this.bookService.bookState$)
  );
  dashboardConfig$ = this.dashboardConfigService.config$;

  private scrollerBooksCache = new Map<string, Observable<Book[]>>();

  isLibrariesEmpty$: Observable<boolean> = inject(LibraryService).libraryState$.pipe(
    map(state => !state.libraries || state.libraries.length === 0)
  );

  ScrollerType = ScrollerType;

  ngOnInit(): void {
    this.pageTitle.setPageTitle(this.t.translate('dashboard.main.pageTitle'));

    this.dashboardConfig$.subscribe(() => {
      this.scrollerBooksCache.clear();
    });

    this.magicShelfService.shelvesState$.subscribe(() => {
      this.scrollerBooksCache.clear();
    });
  }

  private getLastReadBooks(maxItems: number, sortBy?: string): Observable<Book[]> {
    return this.bookService.bookState$.pipe(
      map((state: BookState) => {
        let books = (state.books || []).filter(book =>
          book.lastReadTime &&
          (book.readStatus === ReadStatus.READING || book.readStatus === ReadStatus.RE_READING || book.readStatus === ReadStatus.PAUSED) &&
          this.hasEbookProgress(book)
        );
        books = books.sort((a, b) => {
          const aTime = new Date(a.lastReadTime!).getTime();
          const bTime = new Date(b.lastReadTime!).getTime();
          return bTime - aTime;
        });
        return books.slice(0, maxItems);
      })
    );
  }

  private getLastListenedBooks(maxItems: number): Observable<Book[]> {
    return this.bookService.bookState$.pipe(
      map((state: BookState) => {
        let books = (state.books || []).filter(book =>
          book.lastReadTime &&
          (book.readStatus === ReadStatus.READING || book.readStatus === ReadStatus.RE_READING || book.readStatus === ReadStatus.PAUSED) &&
          book.audiobookProgress
        );
        books = books.sort((a, b) => {
          const aTime = new Date(a.lastReadTime!).getTime();
          const bTime = new Date(b.lastReadTime!).getTime();
          return bTime - aTime;
        });
        return books.slice(0, maxItems);
      })
    );
  }

  private hasEbookProgress(book: Book): boolean {
    return !!(book.epubProgress || book.pdfProgress || book.cbxProgress || book.koreaderProgress || book.koboProgress);
  }

  private getLatestAddedBooks(maxItems: number, sortBy?: string): Observable<Book[]> {
    return this.bookService.bookState$.pipe(
      map((state: BookState) => {
        let books = (state.books || []).filter(book => book.addedOn);

        books = books.sort((a, b) => {
          const aTime = new Date(a.addedOn!).getTime();
          const bTime = new Date(b.addedOn!).getTime();
          return bTime - aTime;
        });

        return books.slice(0, maxItems);
      })
    );
  }

  private getRandomBooks(maxItems: number, sortBy?: string): Observable<Book[]> {
    return this.bookService.bookState$.pipe(
      map((state: BookState) => {
        const excludedStatuses = new Set<ReadStatus>([
          ReadStatus.READ,
          ReadStatus.PARTIALLY_READ,
          ReadStatus.READING,
          ReadStatus.PAUSED,
          ReadStatus.WONT_READ,
          ReadStatus.ABANDONED
        ]);

        const candidates = (state.books || []).filter(book =>
          !book.readStatus || !excludedStatuses.has(book.readStatus)
        );

        return this.shuffleBooks(candidates, maxItems);
      })
    );
  }

  private getMagicShelfBooks(shelfId: number, maxItems?: number, sortBy?: string): Observable<Book[]> {
    return this.magicShelfService.getShelf(shelfId).pipe(
      switchMap((shelf) => {
        if (!shelf) return this.bookService.bookState$.pipe(map(() => []));

        let group: GroupRule;
        try {
          group = JSON.parse(shelf.filterJson);
        } catch (e) {
          console.error('Invalid filter JSON', e);
          return this.bookService.bookState$.pipe(map(() => []));
        }

        return this.bookService.bookState$.pipe(
          map((state: BookState) => {
            const allBooks = state.books || [];
            const filteredBooks = allBooks.filter((book) =>
              this.ruleEvaluatorService.evaluateGroup(book, group, allBooks)
            );

            return maxItems ? filteredBooks.slice(0, maxItems) : filteredBooks;
          })
        );
      })
    );
  }

  getBooksForScroller(config: ScrollerConfig): Observable<Book[]> {
    if (!this.scrollerBooksCache.has(config.id)) {
      const books$ = this.libraryPaging.enabled$.pipe(
        switchMap(paged => paged ? this.pagedScrollerBooks(config) : this.scrollerBooks(config))
      );
      this.scrollerBooksCache.set(config.id, books$.pipe(shareReplay(1)));
    }

    return this.scrollerBooksCache.get(config.id)!;
  }

  /** A row from the server: a sort and a small page, then the same checks the full-library row makes. */
  private pagedScrollerBooks(config: ScrollerConfig): Observable<Book[]> {
    const max = config.maxItems || DEFAULT_MAX_ITEMS;
    const inProgress = ['read_status:READING', 'read_status:RE_READING', 'read_status:PAUSED'];
    switch (config.type) {
      case ScrollerType.LAST_READ:
        // Some recently read books are audiobooks, shown in their own row; ask for extra to fill this one.
        return this.pagedRow({facets: inProgress, facetLogic: 'or', sort: '-lastReadTime'}, Math.min(max * 3, 100),
          book => !!book.lastReadTime && this.hasEbookProgress(book), max);
      case ScrollerType.LAST_LISTENED:
        return this.pagedRow({facets: inProgress, facetLogic: 'or', sort: '-lastReadTime'}, Math.min(max * 3, 100),
          book => !!book.lastReadTime && !!book.audiobookProgress, max);
      case ScrollerType.LATEST_ADDED:
        return this.pagedRow({facets: [], sort: '-addedOn'}, max);
      case ScrollerType.RANDOM: {
        const started = [ReadStatus.READ, ReadStatus.PARTIALLY_READ, ReadStatus.READING, ReadStatus.PAUSED, ReadStatus.WONT_READ, ReadStatus.ABANDONED];
        return this.pagedRow({facets: started.map(status => `-read_status:${status}`), sort: 'random'}, max);
      }
      case ScrollerType.MAGIC_SHELF: {
        const sort = config.sortField && config.sortDirection
          ? sortParam([this.createSortOption(config.sortField, config.sortDirection)])
          : 'id';
        return this.pagedRow({facets: [`+shelf:magic:${config.magicShelfId}`], sort}, max);
      }
      default:
        return of([]);
    }
  }

  /** The row's page, again a moment after books change (a book finished, added, removed). */
  private pagedRow(request: BrowseRequest, size: number, keep?: (book: Book) => boolean, max?: number): Observable<Book[]> {
    const changes$ = this.bookStateService.bookState$.pipe(
      skip(1),
      filter(state => !this.bookStateService.isRemembered(state)),
      debounceTime(2000)
    );
    return merge(of(null), changes$).pipe(
      switchMap(() => this.bookBrowse.page(request, 0, size).pipe(
        map(page => page.content),
        catchError(() => of([] as Book[]))
      )),
      map(books => keep ? books.filter(keep) : books),
      map(books => max ? books.slice(0, max) : books)
    );
  }

  private scrollerBooks(config: ScrollerConfig): Observable<Book[]> {
    let books$: Observable<Book[]>;

    switch (config.type) {
      case ScrollerType.LAST_READ:
        books$ = this.getLastReadBooks(config.maxItems || DEFAULT_MAX_ITEMS);
        break;
      case ScrollerType.LAST_LISTENED:
        books$ = this.getLastListenedBooks(config.maxItems || DEFAULT_MAX_ITEMS);
        break;
      case ScrollerType.LATEST_ADDED:
        books$ = this.getLatestAddedBooks(config.maxItems || DEFAULT_MAX_ITEMS);
        break;
      case ScrollerType.RANDOM:
        books$ = this.getRandomBooks(config.maxItems || DEFAULT_MAX_ITEMS);
        break;
      case ScrollerType.MAGIC_SHELF:
        books$ = this.getMagicShelfBooks(config.magicShelfId!, config.maxItems).pipe(
          map(books => {
            if (config.sortField && config.sortDirection) {
              const sortOption = this.createSortOption(config.sortField, config.sortDirection);
              return this.sortService.applySort(books, sortOption);
            }
            return books;
          })
        );
        break;
      default:
        books$ = this.bookService.bookState$.pipe(map(() => []));
    }

    return books$;
  }

  private createSortOption(field: string, direction: string): SortOption {
    return {
      field: field,
      direction: direction === 'asc' ? SortDirection.ASCENDING : SortDirection.DESCENDING,
      label: ''
    };
  }

  private shuffleBooks(books: Book[], maxItems: number): Book[] {
    const shuffled = [...books];
    for (let i = shuffled.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [shuffled[i], shuffled[j]] = [shuffled[j], shuffled[i]];
    }
    return shuffled.slice(0, maxItems);
  }

  openDashboardSettings(): void {
    this.dialogLauncher.openDashboardSettingsDialog();
  }

  createNewLibrary() {
    this.dialogLauncher.openLibraryCreateDialog();
  }
}
