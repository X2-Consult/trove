import {inject, Injectable} from '@angular/core';
import {Observable} from 'rxjs';
import {distinctUntilChanged, filter, map, shareReplay} from 'rxjs/operators';
import {AppSettingsService} from '../../../shared/service/app-settings.service';

/**
 * Whether the library is paged on the server (the library_paging admin setting, on by default). When
 * it's off, the book browser, sidebar, dashboard and search load the whole library as they used to.
 */
@Injectable({providedIn: 'root'})
export class LibraryPagingService {
  private readonly appSettings = inject(AppSettingsService);
  private current: boolean | null = null;

  /** Emits once the settings have loaded, then on each change. */
  readonly enabled$: Observable<boolean> = this.appSettings.appSettings$.pipe(
    filter(settings => !!settings),
    map(settings => settings!.libraryPaging !== false),
    distinctUntilChanged(),
    shareReplay({bufferSize: 1, refCount: false})
  );

  constructor() {
    this.enabled$.subscribe(enabled => this.current = enabled);
  }

  /** The setting as last loaded; true until the settings arrive. */
  isEnabled(): boolean {
    return this.current ?? true;
  }
}
