/**
 * The server's book browse API (/api/v1/books/page, /facets, /ids and /counts): one page of books at
 * a time, filtered, sorted and searched on the server.
 */

export interface BrowseLink {
  rel: string | string[];
  href: string;
  type?: string;
}

export interface BrowsePageMetadata {
  /** 0-based page number. */
  number: number;
  size: number;
  totalElements: number;
  totalPages: number;
  /** This page's position, with the sort and its random seed; later pages can continue from it. */
  cursor?: string;
  /** With series collapse: the books in all the items, where totalElements counts items. */
  totalMembers?: number;
}

export interface BrowsePage<T> {
  content: T[];
  page: BrowsePageMetadata;
  links?: BrowseLink[];
}

export interface FacetProperties {
  numberOfItems?: number;
  min?: number;
  max?: number;
}

export interface FacetLink {
  rel: string | string[];
  href: string;
  type?: string;
  templated?: boolean;
  title?: string;
  value?: string;
  properties?: FacetProperties;
}

export interface FacetGroupMetadata {
  rel: string;
  key: string;
  title: string;
  hasItems?: boolean;
}

export interface FacetGroup {
  metadata: FacetGroupMetadata;
  links: FacetLink[];
}

export interface FacetGroupsResponse {
  links?: BrowseLink[];
  facets: FacetGroup[];
}

/** One value of a facet, with how many of the matching books have it. */
export interface FacetValueCount {
  value: string;
  title: string;
  count: number;
}

/** A facet's values, and for number facets the smallest and largest value among the matching books. */
export interface FacetValues {
  values: FacetValueCount[];
  min?: number;
  max?: number;
  /** More values exist than were returned (the server lists 100 at a time). */
  hasMore: boolean;
}

/** The sidebar's numbers for the signed-in user. Maps are keyed by id. */
export interface BookCounts {
  allBooks: number;
  unshelved: number;
  libraries: Record<string, number>;
  shelves: Record<string, number>;
  magicShelves: Record<string, number>;
  series: number;
}

export type FacetLogic = 'and' | 'or' | 'not';

/** What to ask the server for: the same parameters drive a page, its facets, its ids and its counts. */
export interface BrowseRequest {
  /** key:value entries; '+' in front of a key requires the value, '-' excludes it. */
  facets: string[];
  facetLogic?: FacetLogic;
  query?: string;
  /** Comma-separated sort keys, '-' in front for descending. */
  sort?: string;
  collapseSeries?: boolean;
}
