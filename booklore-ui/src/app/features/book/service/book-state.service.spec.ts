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

  it('keeps the books it has, without a new state, when the copies are the same', () => {
    const state = new BookStateService();
    state.rememberBooks([book(1), book(2)]);
    const before = state.getCurrentBookState();
    const kept = before.books![0];
    let emitted = 0;
    state.bookState$.subscribe(() => emitted++);

    state.rememberBooks([book(1), book(2)]);
    expect(state.getCurrentBookState()).toBe(before);
    expect(emitted).toBe(1);

    state.rememberBooks([book(1), book(3)]);
    expect(state.getCurrentBookState().books![0]).toBe(kept);
    expect(state.getCurrentBookState().books!.map(b => b.id)).toEqual([1, 2, 3]);
  });

  it('tells its own merges from other changes', () => {
    const state = new BookStateService();
    state.rememberBooks([book(1)]);
    state.updateBookState({...state.getCurrentBookState(), books: [book(1, 'Edited')]});

    expect(state.isRemembered(state.getCurrentBookState())).toBe(false);
  });
});
