import {Component, ElementRef, HostListener, inject, OnDestroy, OnInit} from '@angular/core';
import {BehaviorSubject, Observable, of, Subscription} from 'rxjs';
import {catchError, debounceTime, distinctUntilChanged, map, switchMap, tap} from 'rxjs/operators';
import {Book} from '../../model/book.model';
import {FormsModule} from '@angular/forms';
import {InputTextModule} from 'primeng/inputtext';
import {BookService} from '../../service/book.service';
import {Button} from 'primeng/button';
import {SlicePipe} from '@angular/common';
import {Skeleton} from 'primeng/skeleton';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {Router} from '@angular/router';
import {IconField} from 'primeng/iconfield';
import {InputIcon} from 'primeng/inputicon';
import {HeaderFilter} from '../book-browser/filters/HeaderFilter';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {LibraryPagingService} from '../../service/library-paging.service';
import {BookBrowseService} from '../../service/book-browse.service';

const MAX_RESULTS = 50;

@Component({
  selector: 'app-book-searcher',
  templateUrl: './book-searcher.component.html',
  imports: [
    FormsModule,
    InputTextModule,
    Button,
    SlicePipe,
    Skeleton,
    IconField,
    InputIcon,
    TranslocoDirective,
  ],
  styleUrls: ['./book-searcher.component.scss'],
  standalone: true
})
export class BookSearcherComponent implements OnInit, OnDestroy {
  searchQuery: string = '';
  books: Book[] = [];
  isLoading = false;
  activeIndex = -1;
  #searchSubject = new BehaviorSubject<string>('');
  #subscription!: Subscription;
  isSearchFocused = false;

  private bookService = inject(BookService);
  private router = inject(Router);
  protected urlHelper = inject(UrlHelperService);
  private readonly t = inject(TranslocoService);
  private elRef = inject(ElementRef);
  private libraryPaging = inject(LibraryPagingService);
  private bookBrowse = inject(BookBrowseService);
  private headerFilter = new HeaderFilter(
    this.#searchSubject.pipe(debounceTime(200), distinctUntilChanged())
  );

  ngOnInit(): void {
    this.#subscription = this.libraryPaging.enabled$.pipe(
      switchMap(paged => paged ? this.searchServer() : this.searchLoadedLibrary())
    ).subscribe({
      next: books => {
        this.isLoading = false;
        this.activeIndex = -1;
        const term = this.searchQuery.trim();
        this.books = term.length >= 2 ? books.slice(0, MAX_RESULTS) : [];
      }
    });
  }

  /** The library is paged: the server searches it, so the whole library isn't loaded for this. */
  private searchServer(): Observable<Book[]> {
    return this.#searchSubject.pipe(
      debounceTime(300),
      distinctUntilChanged(),
      tap(term => this.isLoading = term.length >= 2),
      switchMap(term => term.length < 2
        ? of([] as Book[])
        : this.bookBrowse.page({facets: [], query: term, sort: 'title'}, 0, MAX_RESULTS).pipe(
          map(page => page.content),
          catchError(() => of([] as Book[]))
        ))
    );
  }

  private searchLoadedLibrary(): Observable<Book[]> {
    return this.bookService.bookState$.pipe(
      tap(() => {
        if (this.searchQuery.trim().length >= 2) {
          this.isLoading = true;
        }
      }),
      switchMap(bookState => this.headerFilter.filter(bookState)),
      map(filteredState => filteredState.books || []),
      catchError(() => of([] as Book[]))
    );
  }

  getAuthorNames(authors: string[] | undefined): string {
    return authors?.join(', ') || this.t.translate('book.searcher.unknownAuthor');
  }

  getPublishedYear(publishedDate: string | undefined): string | null {
    if (!publishedDate) return null;
    const year = publishedDate.split('-')[0];
    return year && year.length === 4 ? year : null;
  }

  getSeriesInfo(seriesName: string | undefined, seriesNumber: number | null | undefined): string | null {
    if (!seriesName) return null;
    if (seriesNumber) {
      return `${seriesName} #${seriesNumber}`;
    }
    return seriesName;
  }

  onSearchInputChange(): void {
    this.#searchSubject.next(this.searchQuery.trim());
  }

  onBookClick(book: Book): void {
    this.clearSearch();
    this.router.navigate(['/book', book.id], {
      queryParams: {tab: 'view'}
    });
  }

  clearSearch(): void {
    this.searchQuery = '';
    this.books = [];
    this.isLoading = false;
  }

  get isDropdownOpen(): boolean {
    return this.books.length > 0 || this.isLoading;
  }

  @HostListener('document:click', ['$event'])
  onDocumentClick(event: Event): void {
    if (!this.elRef.nativeElement.contains(event.target)) {
      this.clearSearch();
      this.isSearchFocused = false;
    }
  }

  onKeydown(event: KeyboardEvent): void {
    if (!this.isDropdownOpen) return;

    switch (event.key) {
      case 'ArrowDown':
        this.activeIndex = Math.min(this.activeIndex + 1, this.books.length - 1);
        event.preventDefault();
        break;
      case 'ArrowUp':
        this.activeIndex = Math.max(this.activeIndex - 1, 0);
        event.preventDefault();
        break;
      case 'Enter':
        if (this.activeIndex >= 0 && this.activeIndex < this.books.length) {
          this.onBookClick(this.books[this.activeIndex]);
        }
        break;
      case 'Escape':
        this.clearSearch();
        (event.target as HTMLElement).blur();
        break;
    }
  }

  ngOnDestroy(): void {
    if (this.#subscription) {
      this.#subscription.unsubscribe();
    }
  }
}
