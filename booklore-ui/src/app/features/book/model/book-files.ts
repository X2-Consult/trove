import {Book, BookFile} from './book.model';

/**
 * A book's book-format files: its main file, then its other formats. Sizes, names, paths and types
 * are only on these. The server sends none of them on the book itself, whatever the Book type says.
 */
export function bookFormatFiles(book: Book): BookFile[] {
  return [book.primaryFile, ...(book.alternativeFormats ?? [])].filter((file): file is BookFile => !!file);
}

/**
 * The file a book is sorted and filtered by, as the server does it: its first book-format file in
 * ID order. That's its main file unless the library prefers a format added later. Physical books
 * have none.
 */
export function firstBookFile(book: Book): BookFile | undefined {
  return bookFormatFiles(book).reduce<BookFile | undefined>(
    (first, file) => (first === undefined || file.id < first.id ? file : first), undefined);
}
