import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {TranslocoTestingModule} from '@jsverse/transloco';
import {ReaderBookMetadataDialogComponent} from './metadata-dialog.component';
import {UrlHelperService} from '../../../../shared/service/url-helper.service';
import {Book, BookFile} from '../../../book/model/book.model';

const main: BookFile = {id: 1, bookId: 9, bookType: 'EPUB', fileName: 'main.epub', fileSizeKb: 512};
const other: BookFile = {id: 2, bookId: 9, bookType: 'PDF', fileName: 'other.pdf', fileSizeKb: 3072};
// As the server sends it: sizes and names only on the book's files.
const book: Book = {id: 9, libraryId: 1, libraryName: 'Library', metadata: {bookId: 9, title: 'A Book'},
  primaryFile: main, alternativeFormats: [other]};

describe('ReaderBookMetadataDialogComponent', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [
        ReaderBookMetadataDialogComponent,
        TranslocoTestingModule.forRoot({
          langs: {en: {readerEbook: {metadataDialog: {fileInformation: 'File Information', fileSize: 'File Size', fileName: 'File Name'}}}},
          translocoConfig: {availableLangs: ['en'], defaultLang: 'en'}
        })
      ],
      providers: [{provide: UrlHelperService, useValue: {getCoverUrl: () => null}}]
    });
  });

  const fileInfo = (file: BookFile | null) => {
    const fixture = TestBed.createComponent(ReaderBookMetadataDialogComponent);
    fixture.componentRef.setInput('book', book);
    fixture.componentRef.setInput('file', file);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    return text.includes('File Information') ? text : null;
  };

  it('shows the file the reader has open', () => {
    const text = fileInfo(other);
    expect(text).toContain('other.pdf');
    expect(text).toContain('3.00 MB');
  });

  it('shows the main file when no file is given', () => {
    const text = fileInfo(null);
    expect(text).toContain('main.epub');
    expect(text).toContain('512.0 KB');
  });
});
