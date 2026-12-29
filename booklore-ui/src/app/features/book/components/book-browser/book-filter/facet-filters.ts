import {ReadStatus} from '../../../model/book.model';
import {FacetValueCount} from '../../../model/browse.model';
import {fromFacetValue} from '../../../service/browse-request';
import {
  AGE_RATING_OPTIONS,
  BOOK_FORMAT_LABELS,
  CONTENT_RATING_LABELS,
  FILE_SIZE_RANGES,
  Filter,
  FilterType,
  FilterValue,
  MATCH_SCORE_RANGES,
  PAGE_COUNT_RANGES,
  RATING_OPTIONS_10,
  RATING_RANGES_5,
  RangeConfig,
  READ_STATUS_LABELS
} from './book-filter.config';

/** Names the server doesn't send: libraries and shelves are listed by id. */
export interface FacetNames {
  libraries: Map<number, string>;
  shelves: Map<number, string>;
}

const RANGES: Partial<Record<FilterType, readonly RangeConfig[]>> = {
  amazonRating: RATING_RANGES_5,
  goodreadsRating: RATING_RANGES_5,
  hardcoverRating: RATING_RANGES_5,
  pageCount: PAGE_COUNT_RANGES,
  fileSize: FILE_SIZE_RANGES,
  matchScore: MATCH_SCORE_RANGES,
  personalRating: RATING_OPTIONS_10,
  ageRating: AGE_RATING_OPTIONS
};

const COMIC_ROLE_NAMES: Record<string, string> = {
  penciller: 'Penciller', inker: 'Inker', colorist: 'Colorist',
  letterer: 'Letterer', coverArtist: 'Cover Artist', editor: 'Editor'
};

/**
 * A filter's values from the server, as the sidebar lists them: the value the filter and the URL
 * use, the name shown (as the in-browser lists name them), and the count. Values the web app has
 * no filter for (a magic shelf under "shelf", an age rating it doesn't list) are left out.
 */
export function facetFilters(type: FilterType, values: FacetValueCount[], names: FacetNames): Filter[] {
  const filters: Filter[] = [];
  for (const facetValue of values) {
    const value = filterValue(type, facetValue.value, names);
    if (value) filters.push({value, bookCount: facetValue.count});
  }
  if (RANGES[type]) {
    // Bands and ratings in their own order, as the in-browser list has them.
    filters.sort((a, b) => (a.value.sortIndex ?? 999) - (b.value.sortIndex ?? 999));
  }
  return filters;
}

function filterValue(type: FilterType, serverValue: string, names: FacetNames): FilterValue | null {
  const id = fromFacetValue(type, serverValue);
  if (id === null) return null;
  const ranges = RANGES[type];
  if (ranges) {
    const range = ranges.find(r => r.id === id);
    return range ? {id: range.id, name: range.label, sortIndex: range.sortIndex} : null;
  }
  switch (type) {
    case 'library':
      return {id, name: names.libraries.get(id as number) ?? `Library ${id}`};
    case 'shelf': {
      const name = names.shelves.get(id as number);
      return name ? {id, name} : null;
    }
    case 'readStatus': {
      const status = (String(id) in READ_STATUS_LABELS ? id : ReadStatus.UNSET) as ReadStatus;
      return {id: status, name: READ_STATUS_LABELS[status]};
    }
    case 'bookType':
      return {id, name: BOOK_FORMAT_LABELS[String(id)] ?? String(id)};
    case 'contentRating':
      return {id, name: CONTENT_RATING_LABELS[String(id)] ?? String(id)};
    case 'shelfStatus':
      return {id, name: id === 'shelved' ? 'Shelved' : 'Unshelved'};
    case 'comicCreator': {
      const text = String(id);
      const colon = text.lastIndexOf(':');
      if (colon < 0) return {id, name: text};
      const role = text.substring(colon + 1);
      return {id, name: `${text.substring(0, colon)} (${COMIC_ROLE_NAMES[role] ?? role})`};
    }
    default:
      return {id, name: String(id)};
  }
}

/** Facets of names, which can have thousands of values; the server lists 100 at a time and can search them. */
export const SEARCHABLE_FILTERS: ReadonlySet<FilterType> = new Set<FilterType>([
  'author', 'category', 'tag', 'mood', 'series', 'publisher', 'language', 'narrator',
  'comicCharacter', 'comicTeam', 'comicLocation', 'comicCreator'
]);
