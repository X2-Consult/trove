import {BrowseRequest, FacetLogic} from '../model/browse.model';
import {SortDirection, SortOption} from '../model/sort.model';
import {
  FILE_SIZE_RANGES,
  FilterType,
  MATCH_SCORE_RANGES,
  PAGE_COUNT_RANGES,
  RATING_RANGES_5,
  RangeConfig
} from '../components/book-browser/book-filter/book-filter.config';
import {BookFilterMode} from '../../settings/user-management/user.service';

/**
 * Turns the book browser's view, filters, search and sort into a request for the server's browse
 * API, and the server's facet values back into the filter values the sidebar and the URL use. The
 * URL keeps the web app's own filter names and values, so saved links and the links other screens
 * build (an author's name, a genre) keep working.
 */

/** Which books a screen shows, before any filter: a library, a shelf, a magic shelf or the rest. */
export type BrowseView =
  | {kind: 'all'}
  | {kind: 'unshelved'}
  | {kind: 'library'; id: number}
  | {kind: 'shelf'; id: number}
  | {kind: 'magicShelf'; id: number};

export const FACET_KEYS: Readonly<Record<FilterType, string>> = {
  author: 'author',
  category: 'genre',
  series: 'series',
  bookType: 'file_type',
  readStatus: 'read_status',
  personalRating: 'personal_rating',
  publisher: 'publisher',
  matchScore: 'match_score',
  library: 'library',
  shelf: 'shelf',
  shelfStatus: 'shelf_status',
  tag: 'tag',
  publishedDate: 'published_year',
  fileSize: 'file_size',
  amazonRating: 'amazon_rating',
  goodreadsRating: 'goodreads_rating',
  hardcoverRating: 'hardcover_rating',
  language: 'language',
  pageCount: 'page_count',
  mood: 'mood',
  ageRating: 'age_rating',
  contentRating: 'content_rating',
  narrator: 'narrator',
  comicCharacter: 'comic_character',
  comicTeam: 'comic_team',
  comicLocation: 'comic_location',
  comicCreator: 'comic_creator'
};

/** The server's value for a range: "min..<max", or "min..*" for the top band. */
function band(range: RangeConfig, scale: number, top: number): string {
  const min = round(range.min * scale);
  return range.max >= top ? `${min}..*` : `${min}..<${round(range.max * scale)}`;
}

function round(value: number): number {
  return Math.round(value * 100) / 100;
}

interface Bands {
  ranges: readonly RangeConfig[];
  scale: number;
  /** A range reaching this has no top on the server. */
  top: number;
}

const OPEN: Omit<Bands, 'ranges'> = {scale: 1, top: Infinity};

const BANDED: Partial<Record<FilterType, Bands>> = {
  amazonRating: {ranges: RATING_RANGES_5, ...OPEN},
  goodreadsRating: {ranges: RATING_RANGES_5, ...OPEN},
  hardcoverRating: {ranges: RATING_RANGES_5, ...OPEN},
  pageCount: {ranges: PAGE_COUNT_RANGES, ...OPEN},
  fileSize: {ranges: FILE_SIZE_RANGES, ...OPEN},
  // The web app scores 0–1, its top band reaching 1.01; the server scores 0–100.
  matchScore: {ranges: MATCH_SCORE_RANGES, scale: 100, top: 1}
};

/** A filter value as the server's facet takes it. */
export function toFacetValue(type: FilterType, value: unknown): string | null {
  if (value === null || value === undefined || value === '') return null;
  const banded = BANDED[type];
  if (banded) {
    const id = Number(value);
    const range = banded.ranges.find(r => r.id === id);
    return range ? band(range, banded.scale, banded.top) : null;
  }
  return String(value);
}

/** A server facet value as the filter takes it, or null for one the web app has no filter for. */
export function fromFacetValue(type: FilterType, value: string): string | number | null {
  const banded = BANDED[type];
  if (banded) {
    const range = banded.ranges.find(r => band(r, banded.scale, banded.top) === value);
    return range ? range.id : null;
  }
  switch (type) {
    case 'library':
    case 'shelf':
    case 'personalRating':
    case 'ageRating': {
      const id = Number(value);
      // Magic shelves are listed too ("magic:3"); the shelf filter takes only shelves.
      return Number.isFinite(id) ? id : null;
    }
    case 'comicCreator':
      return comicCreatorValue(value);
    default:
      return value;
  }
}

/** "name:COVER_ARTIST" from the server is "name:coverArtist" in the web app. */
function comicCreatorValue(value: string): string {
  const colon = value.lastIndexOf(':');
  if (colon < 0) return value;
  const role = value.substring(colon + 1).toLowerCase().replace(/_([a-z])/g, (_, c: string) => c.toUpperCase());
  return `${value.substring(0, colon)}:${role}`;
}

/** The view as a facet. It's required ('+'), so an "Or" filter on the same key can't widen it. */
export function viewFacet(view: BrowseView): string | null {
  switch (view.kind) {
    case 'library':
      return `+library:${view.id}`;
    case 'shelf':
      return `+shelf:${view.id}`;
    case 'magicShelf':
      return `+shelf:magic:${view.id}`;
    case 'unshelved':
      return '+shelf_status:unshelved';
    default:
      return null;
  }
}

export function facetLogic(mode: BookFilterMode | null | undefined): FacetLogic {
  switch (mode) {
    case 'or':
      return 'or';
    case 'not':
      return 'not';
    default:
      // 'single' allows one value per filter, so "and" and "or" are the same; the web app uses and.
      return 'and';
  }
}

/** "title,-addedOn": the sort keys are the web app's field names, '-' for descending. */
export function sortParam(criteria: SortOption[] | null | undefined): string {
  const keys = (criteria ?? [])
    .filter(c => !!c.field)
    .map(c => (c.direction === SortDirection.DESCENDING ? '-' : '') + c.field);
  return keys.length ? keys.join(',') : '-addedOn';
}

export interface BrowseRequestInput {
  view: BrowseView;
  filters?: Record<string, unknown[]> | null;
  filterMode?: BookFilterMode | null;
  search?: string | null;
  sort?: SortOption[] | null;
  collapseSeries?: boolean;
}

export function buildBrowseRequest(input: BrowseRequestInput): BrowseRequest {
  const facets: string[] = [];
  const view = viewFacet(input.view);
  if (view) facets.push(view);
  for (const [type, values] of Object.entries(input.filters ?? {})) {
    const key = FACET_KEYS[type as FilterType];
    if (!key || !Array.isArray(values)) continue;
    for (const value of values) {
      const facetValue = toFacetValue(type as FilterType, value);
      if (facetValue !== null) facets.push(`${key}:${facetValue}`);
    }
  }
  return {
    facets,
    facetLogic: facetLogic(input.filterMode),
    query: input.search?.trim() || undefined,
    sort: sortParam(input.sort),
    collapseSeries: input.collapseSeries || undefined
  };
}
