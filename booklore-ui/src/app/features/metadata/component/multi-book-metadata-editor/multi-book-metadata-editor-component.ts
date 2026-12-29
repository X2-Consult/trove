import {Component, inject, OnDestroy, OnInit} from '@angular/core';
import {Tab, TabList, TabPanel, TabPanels, Tabs} from 'primeng/tabs';
import {Book} from '../../../book/model/book.model';
import {DynamicDialogConfig, DynamicDialogRef} from 'primeng/dynamicdialog';
import {BookService} from '../../../book/service/book.service';
import {BehaviorSubject, combineLatest, concat, Observable, Subject} from 'rxjs';
import {ignoreElements} from 'rxjs/operators';
import {BookBrowseService} from '../../../book/service/book-browse.service';
import {BookStateService} from '../../../book/service/book-state.service';
import {LibraryPagingService} from '../../../book/service/library-paging.service';
import {UserService} from '../../../settings/user-management/user.service';
import {distinctUntilChanged, filter, map, shareReplay, switchMap, takeUntil} from 'rxjs/operators';
import {MetadataEditorComponent} from '../book-metadata-center/metadata-editor/metadata-editor.component';
import {MetadataSearcherComponent} from '../book-metadata-center/metadata-searcher/metadata-searcher.component';
import {Button} from 'primeng/button';

@Component({
  selector: 'app-multi-book-metadata-editor-component',
  imports: [
    MetadataEditorComponent,
    MetadataSearcherComponent,
    Tab,
    TabList,
    TabPanel,
    TabPanels,
    Tabs,
    Button
  ],
  templateUrl: './multi-book-metadata-editor-component.html',
  standalone: true,
  styleUrl: './multi-book-metadata-editor-component.scss'
})
export class MultiBookMetadataEditorComponent implements OnInit, OnDestroy {

  bookIds: number[] = [];
  filteredBooks: Book[] = [];
  loading = false;

  currentIndex$ = new BehaviorSubject<number>(0);
  book$!: Observable<Book>;

  canEditMetadata = false;
  admin = false;

  private readonly config = inject(DynamicDialogConfig);
  readonly ref = inject(DynamicDialogRef);
  private readonly bookService = inject(BookService);
  private readonly userService = inject(UserService);
  private readonly bookBrowse = inject(BookBrowseService);
  private readonly bookStateService = inject(BookStateService);
  private readonly libraryPaging = inject(LibraryPagingService);

  private readonly destroy$ = new Subject<void>();

  ngOnInit(): void {
    this.bookIds = this.config.data?.bookIds ?? [];

    this.userService.userState$.pipe(
      filter(userState => !!userState?.user && userState.loaded),
      takeUntil(this.destroy$)
    ).subscribe(userState => {
      const userPermissions = userState.user?.permissions;
      this.canEditMetadata = userPermissions?.canEditMetadata ?? false;
      this.admin = userPermissions?.admin ?? false;
    });

    // Paged: fetch the selected books that weren't loaded, then follow them in the book state,
    // instead of loading the whole library.
    const books$ = this.libraryPaging.isEnabled()
      ? concat(this.bookBrowse.booksByIds(this.bookIds).pipe(ignoreElements()), this.bookStateService.bookState$)
      : this.bookService.bookState$;
    const filteredBooks$ = books$.pipe(
      map(state => state.books?.filter(book =>
        !!book?.metadata && this.bookIds.includes(book.id)
      ) ?? []),
      filter(books => books.length > 0),
      map(books => {
        this.filteredBooks = books;
        return books;
      }),
      takeUntil(this.destroy$)
    );

    this.book$ = combineLatest([filteredBooks$, this.currentIndex$]).pipe(
      map(([books, index]) => books[index]),
      filter((book): book is Book => !!book),
      distinctUntilChanged((a, b) => a.id === b.id && a.metadata === b.metadata),
      switchMap(book =>
        this.bookService.getBookByIdFromAPI(book.id, true)
      ),
      takeUntil(this.destroy$),
      shareReplay({bufferSize: 1, refCount: true})
    );
  }

  ngOnDestroy(): void {
    this.destroy$.next();
    this.destroy$.complete();
    this.currentIndex$.complete();
  }

  handleNextBook() {
    const next = this.currentIndex$.value + 1;
    if (next < this.filteredBooks.length) {
      this.currentIndex$.next(next);
    }
  }

  handlePreviousBook() {
    const prev = this.currentIndex$.value - 1;
    if (prev >= 0) {
      this.currentIndex$.next(prev);
    }
  }

  handleCloseDialogButton() {
    this.ref.close();
  }

  get disableNext(): boolean {
    return this.currentIndex$.value >= this.filteredBooks.length - 1;
  }

  get disablePrevious(): boolean {
    return this.currentIndex$.value <= 0;
  }
}
