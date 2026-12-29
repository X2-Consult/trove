import {describe, expect, it} from 'vitest';
import {BookStateService} from './book-state.service';
import {Book} from '../model/book.model';

const book = (id: number, title = `Book ${id}`) => ({id, metadata: {title}} as unknown as Book);

describe('BookStateService.rememberBooks', () => {
  it('keeps paged books without marking the library loaded', () => {
    const state = new BookStateService();
    state.rememberBooks([book(1), book(2)]);

    const current = state.getCurrentBookState();
    expect(current.books?.map(b => b.id)).toEqual([1, 2]);
    expect(current.loaded).toBe(false);
    expect(state.isRemembered(current)).toBe(true);
  });

  it('replaces books it already has and adds the rest', () => {
    const state = new BookStateService();
    state.rememberBooks([book(1), book(2)]);
    state.rememberBooks([book(2, 'Changed'), book(3)]);

    const books = state.getCurrentBookState().books!;
    expect(books.map(b => b.id)).toEqual([1, 2, 3]);
    expect(books[1].metadata?.title).toBe('Changed');
  });

  it('keeps the whole library loaded when it already is', () => {
    const state = new BookStateService();
    state.updateBookState({books: [book(1)], loaded: true, error: null});
    state.rememberBooks([book(1, 'Changed')]);

    expect(state.getCurrentBookState().loaded).toBe(true);
    expect(state.getCurrentBookState().books![0].metadata?.title).toBe('Changed');
  });

  it('tells its own merges from other changes', () => {
    const state = new BookStateService();
    state.rememberBooks([book(1)]);
    state.updateBookState({...state.getCurrentBookState(), books: [book(1, 'Edited')]});

    expect(state.isRemembered(state.getCurrentBookState())).toBe(false);
  });
});
