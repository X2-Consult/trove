import {describe, expect, it} from 'vitest';
import {buildBrowseRequest, facetLogic, fromFacetValue, sortParam, toFacetValue, viewFacet} from './browse-request';
import {SortDirection} from '../model/sort.model';
import {FILE_SIZE_RANGES, MATCH_SCORE_RANGES, PAGE_COUNT_RANGES, RATING_RANGES_5} from '../components/book-browser/book-filter/book-filter.config';
import {moveCursor} from '../components/book-browser/paged-book-list.service';
import {facetFilters} from '../components/book-browser/book-filter/facet-filters';
import {yearMatches} from '../components/book-browser/filters/sidebar-filter';

// The server's bands (BookFacetRegistry.java); each web app range must name one of them.
const SERVER_RATING_BANDS = ['0..<1', '1..<2', '2..<3', '3..<4', '4..<4.5', '4.5..*'];
const SERVER_PAGE_COUNT_BANDS = ['0..<50', '50..<100', '100..<200', '200..<400', '400..<600', '600..<1000', '1000..*'];
const SERVER_FILE_SIZE_BANDS = ['0..<1024', '1024..<10240', '10240..<51200', '51200..<102400', '102400..<256000',
  '256000..<512000', '512000..<1048576', '1048576..<2097152', '2097152..<5242880', '5242880..*'];
const SERVER_MATCH_SCORE_BANDS = ['95..*', '90..<95', '80..<90', '70..<80', '50..<70', '30..<50', '0..<30'];

describe('browse request', () => {
  it('names each web app range as the server band it is', () => {
    expect(RATING_RANGES_5.map(r => toFacetValue('amazonRating', r.id))).toEqual(SERVER_RATING_BANDS);
    expect(PAGE_COUNT_RANGES.map(r => toFacetValue('pageCount', r.id))).toEqual(SERVER_PAGE_COUNT_BANDS);
    expect([...FILE_SIZE_RANGES].sort((a, b) => a.sortIndex - b.sortIndex).map(r => toFacetValue('fileSize', r.id)))
      .toEqual(SERVER_FILE_SIZE_BANDS);
    expect(MATCH_SCORE_RANGES.map(r => toFacetValue('matchScore', r.id))).toEqual(SERVER_MATCH_SCORE_BANDS);
  });

  it('reads each server band back as the web app range', () => {
    for (const range of MATCH_SCORE_RANGES) {
      expect(fromFacetValue('matchScore', toFacetValue('matchScore', range.id)!)).toBe(range.id);
    }
    for (const range of FILE_SIZE_RANGES) {
      expect(fromFacetValue('fileSize', toFacetValue('fileSize', range.id)!)).toBe(range.id);
    }
    expect(fromFacetValue('pageCount', '1..<2')).toBeNull();
  });

  it('keeps file size links made before the missing bands were added', () => {
    // Ids 0–7 meant the same sizes before ids 8 and 9 came.
    expect(toFacetValue('fileSize', 4)).toBe('256000..<512000');
    expect(toFacetValue('fileSize', 7)).toBe('5242880..*');
  });

  it('reads ids back as numbers, and leaves out magic shelves', () => {
    expect(fromFacetValue('library', '3')).toBe(3);
    expect(fromFacetValue('shelf', '7')).toBe(7);
    expect(fromFacetValue('shelf', 'magic:2')).toBeNull();
    expect(fromFacetValue('author', 'Some Author')).toBe('Some Author');
  });

  it('reads a comic creator role as the web app names it', () => {
    expect(fromFacetValue('comicCreator', 'Some Artist:COVER_ARTIST')).toBe('Some Artist:coverArtist');
    expect(fromFacetValue('comicCreator', 'Some Artist:PENCILLER')).toBe('Some Artist:penciller');
  });

  it('requires the view, so an "Or" filter on the same key cannot widen it', () => {
    expect(viewFacet({kind: 'all'})).toBeNull();
    expect(viewFacet({kind: 'library', id: 2})).toBe('+library:2');
    expect(viewFacet({kind: 'shelf', id: 5})).toBe('+shelf:5');
    expect(viewFacet({kind: 'magicShelf', id: 9})).toBe('+shelf:magic:9');
    expect(viewFacet({kind: 'unshelved'})).toBe('+shelf_status:unshelved');
  });

  it('maps the filter modes', () => {
    expect(facetLogic('and')).toBe('and');
    expect(facetLogic('or')).toBe('or');
    expect(facetLogic('not')).toBe('not');
    expect(facetLogic('single')).toBe('and');
    expect(facetLogic(undefined)).toBe('and');
  });

  it('sorts by the web app field names, with a default', () => {
    expect(sortParam([
      {field: 'seriesName', direction: SortDirection.ASCENDING, label: ''},
      {field: 'addedOn', direction: SortDirection.DESCENDING, label: ''}
    ])).toBe('seriesName,-addedOn');
    expect(sortParam([])).toBe('-addedOn');
  });

  it('builds one request from the view, filters, mode, search and sort', () => {
    const request = buildBrowseRequest({
      view: {kind: 'library', id: 1},
      filters: {author: ['First Author', 'Second Author'], category: ['Fantasy'], readStatus: ['UNSET'], fileSize: [8], publishedDate: ['2001..2010']},
      filterMode: 'or',
      search: '  some words ',
      sort: [{field: 'title', direction: SortDirection.ASCENDING, label: ''}],
      collapseSeries: true
    });
    expect(request).toEqual({
      facets: ['+library:1', 'author:First Author', 'author:Second Author', 'genre:Fantasy', 'read_status:UNSET',
        'file_size:102400..<256000', 'published_year:2001..2010'],
      facetLogic: 'or',
      query: 'some words',
      sort: 'title',
      collapseSeries: true
    });
  });

  it('skips filters it does not know and empty values', () => {
    const request = buildBrowseRequest({view: {kind: 'all'}, filters: {unknown: ['x'], author: ['', null as unknown as string]}});
    expect(request.facets).toEqual([]);
    expect(request.query).toBeUndefined();
    expect(request.collapseSeries).toBeUndefined();
  });
});

describe('moveCursor', () => {
  const encode = (state: object) => btoa(JSON.stringify(state)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const decode = (cursor: string) => {
    const base64 = cursor.replace(/-/g, '+').replace(/_/g, '/');
    return JSON.parse(atob(base64 + '='.repeat((4 - base64.length % 4) % 4)));
  };

  it('moves the offset and size and keeps the sort, fingerprint and seed', () => {
    const cursor = encode({o: 0, l: 100, s: 'random', f: 'abc123', r: 417});
    expect(decode(moveCursor(cursor, 300, 100)!)).toEqual({o: 300, l: 100, s: 'random', f: 'abc123', r: 417});
  });

  it('gives up on a cursor it cannot read', () => {
    expect(moveCursor('not a cursor!', 0, 100)).toBeNull();
  });
});

describe('facetFilters', () => {
  const names = {libraries: new Map([[1, 'Main']]), shelves: new Map([[4, 'Favourites']])};

  it('names values as the in-browser lists do and keeps the counts', () => {
    expect(facetFilters('readStatus', [{value: 'UNSET', title: 'UNSET', count: 12}, {value: 'READ', title: 'READ', count: 3}], names))
      .toEqual([{value: {id: 'UNSET', name: 'Unset'}, bookCount: 12}, {value: {id: 'READ', name: 'Read'}, bookCount: 3}]);
    expect(facetFilters('library', [{value: '1', title: '1', count: 5}], names))
      .toEqual([{value: {id: 1, name: 'Main'}, bookCount: 5}]);
    expect(facetFilters('bookType', [{value: 'CBX', title: 'CBX', count: 2}], names))
      .toEqual([{value: {id: 'CBX', name: 'Comic'}, bookCount: 2}]);
  });

  it('leaves out values the web app has no filter for', () => {
    expect(facetFilters('shelf', [{value: '4', title: '4', count: 1}, {value: 'magic:2', title: 'magic:2', count: 9}], names))
      .toEqual([{value: {id: 4, name: 'Favourites'}, bookCount: 1}]);
  });

  it('puts bands in their own order', () => {
    const filters = facetFilters('pageCount', [
      {value: '1000..*', title: '1000..*', count: 1},
      {value: '0..<50', title: '0..<50', count: 9},
      {value: '200..<400', title: '200..<400', count: 40}
    ], names);
    expect(filters.map(f => f.value.id)).toEqual([0, 3, 6]);
  });

  it('names comic creators with their role', () => {
    expect(facetFilters('comicCreator', [{value: 'Some Artist:INKER', title: 'Some Artist:INKER', count: 2}], names))
      .toEqual([{value: {id: 'Some Artist:inker', name: 'Some Artist (Inker)'}, bookCount: 2}]);
  });
});

describe('yearMatches', () => {
  it('matches a year or a range of years', () => {
    expect(yearMatches('2005', 2005)).toBe(true);
    expect(yearMatches(2005, 2005)).toBe(true);
    expect(yearMatches('2004', 2005)).toBe(false);
    expect(yearMatches('2001..2010', 2010)).toBe(true);
    expect(yearMatches('2001..2010', 2011)).toBe(false);
    expect(yearMatches('2001..*', 2050)).toBe(true);
    expect(yearMatches('*..1999', 2000)).toBe(false);
  });
});
