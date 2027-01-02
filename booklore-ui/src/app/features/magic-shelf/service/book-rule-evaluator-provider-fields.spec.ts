import {beforeEach, describe, expect, it} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {BookRuleEvaluatorService} from './book-rule-evaluator.service';
import {Book, BookMetadata, ReadStatus} from '../../book/model/book.model';
import {GroupRule} from '../component/magic-shelf-component';

describe('BookRuleEvaluatorService - provider ratings and box sets', () => {
  let service: BookRuleEvaluatorService;

  beforeEach(() => {
    TestBed.configureTestingModule({});
    service = TestBed.inject(BookRuleEvaluatorService);
  });

  const book = (metadata: Partial<BookMetadata>): Book => ({
    id: 1, libraryId: 1, libraryName: 'Test Library', readStatus: ReadStatus.UNREAD, shelves: [],
    primaryFile: {id: 1, bookId: 1, bookType: 'EPUB', fileName: 'test.epub', filePath: '/path/to/test.epub'},
    metadata: {bookId: 1, title: 'Test Book', ...metadata}
  });

  const rule = (field: string, operator: string, value: string | number): GroupRule => ({
    name: 'test', type: 'group', join: 'and',
    rules: [{field, operator, value} as never]
  });

  it('reads each rating from its own source', () => {
    // Apple Books used to read the Ranobedb rating, and its review count Audible's.
    const b = book({ranobedbRating: 1, applebooksRating: 4.5, audibleReviewCount: 3, applebooksReviewCount: 900, smashwordsRating: 5, smashwordsReviewCount: 2});
    expect(service.evaluateGroup(b, rule('applebooksRating', 'greater_than', 4))).toBe(true);
    expect(service.evaluateGroup(b, rule('ranobedbRating', 'greater_than', 4))).toBe(false);
    expect(service.evaluateGroup(b, rule('applebooksReviewCount', 'greater_than', 100))).toBe(true);
    expect(service.evaluateGroup(b, rule('audibleReviewCount', 'greater_than', 100))).toBe(false);
    expect(service.evaluateGroup(b, rule('smashwordsRating', 'greater_than', 4))).toBe(true);
    expect(service.evaluateGroup(b, rule('smashwordsReviewCount', 'equals', 2))).toBe(true);
  });

  it('matches box sets', () => {
    expect(service.evaluateGroup(book({boxSet: true}), rule('boxSet', 'equals', 'true'))).toBe(true);
    expect(service.evaluateGroup(book({boxSet: false}), rule('boxSet', 'equals', 'true'))).toBe(false);
    expect(service.evaluateGroup(book({boxSet: false}), rule('boxSet', 'equals', 'false'))).toBe(true);
    expect(service.evaluateGroup(book({}), rule('boxSet', 'equals', 'true'))).toBe(false);
  });

  it('checks whether a Smashwords ID is present', () => {
    const r: GroupRule = {name: 'test', type: 'group', join: 'and', rules: [{field: 'metadataPresence', operator: 'equals', value: 'smashwordsId'} as never]};
    expect(service.evaluateGroup(book({smashwordsId: '1972227'}), r)).toBe(true);
    expect(service.evaluateGroup(book({}), r)).toBe(false);
  });
});
