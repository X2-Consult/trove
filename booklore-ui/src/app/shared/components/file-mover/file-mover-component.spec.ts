import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {of} from 'rxjs';
import {DynamicDialogConfig, DynamicDialogRef} from 'primeng/dynamicdialog';
import {MessageService} from 'primeng/api';
import {FileMoverComponent} from './file-mover-component';
import {BookBrowseService} from '../../../features/book/service/book-browse.service';
import {LibraryService} from '../../../features/book/service/library.service';
import {FileOperationsService} from '../../service/file-operations.service';
import {AppSettingsService} from '../../service/app-settings.service';
import {Book} from '../../../features/book/model/book.model';
import {Library} from '../../../features/book/model/library.model';

const library = {id: 1, name: 'Library', paths: [{id: 5, path: '/books/'}], fileNamingPattern: '{authors}/{title}'} as Library;
// As the server sends it: the file's name and folder only on the book's files.
const book: Book = {
  id: 9, libraryId: 1, libraryName: 'Library',
  metadata: {bookId: 9, title: 'A Book', authors: ['Ann Zed']},
  primaryFile: {id: 1, bookId: 9, bookType: 'EPUB', fileName: 'old name.epub', fileSubPath: 'incoming/'}
};

describe('FileMoverComponent', () => {
  let mover: FileMoverComponent;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        {provide: DynamicDialogConfig, useValue: {data: {bookIds: [9]}}},
        {provide: DynamicDialogRef, useValue: {}},
        {provide: BookBrowseService, useValue: {booksByIds: () => of([book])}},
        {provide: LibraryService, useValue: {libraryState$: of({loaded: true, libraries: [library]}), getLibrariesFromState: () => [library]}},
        {provide: FileOperationsService, useValue: {}},
        {provide: MessageService, useValue: {}},
        {provide: AppSettingsService, useValue: {appSettings$: of({uploadPattern: '{title}'})}}
      ]
    });
    mover = TestBed.runInInjectionContext(() => new FileMoverComponent());
  });

  it('previews the move from the book\'s main file', () => {
    const [preview] = mover.filePreviews;
    expect(preview.relativeOriginalPath).toBe('incoming/old name.epub');
    expect(preview.originalPath).toBe('/books/incoming/old name.epub');
    // The library's pattern, with the file's own extension.
    expect(preview.relativeNewPath).toBe('Ann Zed/A Book.epub');
    expect(preview.newPath).toBe('/books/Ann Zed/A Book.epub');
  });
});
