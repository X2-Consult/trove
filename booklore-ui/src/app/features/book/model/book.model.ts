import {Shelf} from './shelf.model';
import {CbxBackgroundColor, CbxFitMode, CbxPageSpread, CbxPageViewMode, CbxScrollMode, NewPdfReaderSetting} from '../../settings/user-management/user.service';
import {BookReview} from '../components/book-reviews/book-review-service';
import {ZoomType} from 'ngx-extended-pdf-viewer';

export type BookType = "PDF" | "EPUB" | "CBX" | "FB2" | "MOBI" | "AZW3" | "AUDIOBOOK";

export enum AdditionalFileType {
  ALTERNATIVE_FORMAT = 'ALTERNATIVE_FORMAT',
  SUPPLEMENTARY = 'SUPPLEMENTARY'
}

export interface FileInfo {
  fileName?: string;
  filePath?: string;
  fileSubPath?: string;
  fileSizeKb?: number;
}

export interface BookFile extends FileInfo {
  id: number;
  bookId: number;
  bookType?: BookType;
  folderBased?: boolean;
  extension?: string;
  addedOn?: string;
}

export interface AdditionalFile extends BookFile {
  additionalFileType?: AdditionalFileType;
  description?: string;
}

/**
 * A book as the server sends it. File names, paths, sizes and types are only on its files
 * (primaryFile, alternativeFormats, supplementaryFiles), never on the book: see book-files.ts.
 */
export interface Book {
  id: number;
  primaryFile?: BookFile;
  libraryId: number;
  libraryName: string;
  metadata?: BookMetadata;
  shelves?: Shelf[];
  lastReadTime?: string;
  addedOn?: string;
  epubProgress?: EpubProgress;
  pdfProgress?: PdfProgress;
  cbxProgress?: CbxProgress;
  audiobookProgress?: AudiobookProgress;
  koreaderProgress?: KoReaderProgress;
  koboProgress?: KoboProgress;
  seriesCount?: number | null;
  seriesBooks?: Book[] | null;
  /** With series collapse on the server: the ids of the series' books this book stands for. */
  seriesBookIds?: number[] | null;
  metadataMatchScore?: number | null;
  personalRating?: number | null;
  readStatus?: ReadStatus;
  dateFinished?: string;
  libraryPath?: { id: number };
  alternativeFormats?: AdditionalFile[];
  supplementaryFiles?: AdditionalFile[];
  isPhysical?: boolean;

  [key: string]: unknown;
}

export interface EpubProgress {
  cfi: string;
  percentage: number;
}

export interface PdfProgress {
  page: number;
  percentage: number;
}

export interface CbxProgress {
  page: number;
  percentage: number;
}

export interface KoReaderProgress {
  percentage: number;
}

export interface KoboProgress {
  percentage: number;
}

export interface AudiobookProgress {
  positionMs: number;
  trackIndex?: number;
  trackPositionMs?: number;
  percentage: number;
}

export interface BookFileProgress {
  bookFileId: number;
  positionData?: string;
  positionHref?: string;
  progressPercent: number;
}

export interface AudiobookChapterInfo {
  index?: number;
  title?: string;
  startTimeMs?: number;
  endTimeMs?: number;
  durationMs?: number;
}

export interface AudiobookMetadata {
  narrator?: string;
  abridged?: boolean | null;
  durationSeconds?: number;
  bitrate?: number;
  sampleRate?: number;
  channels?: number;
  codec?: string;
  chapterCount?: number;
  chapters?: AudiobookChapterInfo[];
  narratorLocked?: boolean;
  abridgedLocked?: boolean;
}

export interface ComicMetadata {
  issueNumber?: string;
  volumeName?: string;
  volumeNumber?: number;
  storyArc?: string;
  storyArcNumber?: number;
  alternateSeries?: string;
  alternateIssue?: string;
  pencillers?: string[];
  inkers?: string[];
  colorists?: string[];
  letterers?: string[];
  coverArtists?: string[];
  editors?: string[];
  imprint?: string;
  format?: string;
  blackAndWhite?: boolean;
  manga?: boolean;
  readingDirection?: string;
  characters?: string[];
  teams?: string[];
  locations?: string[];
  webLink?: string;
  notes?: string;
  issueNumberLocked?: boolean;
  volumeNameLocked?: boolean;
  volumeNumberLocked?: boolean;
  storyArcLocked?: boolean;
  creatorsLocked?: boolean;
  charactersLocked?: boolean;
  teamsLocked?: boolean;
  locationsLocked?: boolean;
}

export interface BookMetadata {
  bookId: number;
  title?: string;
  subtitle?: string;
  publisher?: string;
  publishedDate?: string;
  description?: string;
  seriesName?: string;
  seriesNumber?: number | null;
  seriesTotal?: number | null;
  /** The series' own Goodreads ID; see series-grouping.ts. */
  seriesGoodreadsId?: string | null;
  /** The series' Amazon series ASIN; see series-grouping.ts. */
  seriesAsin?: string | null;
  /** Set by Split / Merge on the series page to put books in one series by hand. */
  seriesGroup?: string | null;
  isbn13?: string;
  isbn10?: string;
  asin?: string;
  goodreadsId?: string;
  comicvineId?: string;
  hardcoverId?: string;
  hardcoverBookId?: number | null;
  googleId?: string;
  pageCount?: number | null;
  /** Worked out from the book's word count rather than read from metadata. */
  pageCountEstimated?: boolean;
  language?: string;
  rating?: number | null;
  reviewCount?: number | null;
  amazonRating?: number | null;
  amazonReviewCount?: number | null;
  goodreadsRating?: number | null;
  goodreadsReviewCount?: number | null;
  hardcoverReviewCount?: number | null;
  lubimyczytacId?: string;
  lubimyczytacRating?: number | null;
  ranobedbId?: string;
  applebooksId?: string;
  smashwordsId?: string;
  ranobedbRating?: number | null;
  applebooksRating?: number | null;
  smashwordsRating?: number | null;
  hardcoverRating?: number | null;
  audibleId?: string;
  audibleRating?: number | null;
  audibleReviewCount?: number | null;
  applebooksReviewCount?: number | null;
  smashwordsReviewCount?: number | null;
  narrator?: string;
  abridged?: boolean | null;
  narratorLocked?: boolean;
  abridgedLocked?: boolean;
  boxSet?: boolean | null;
  boxSetLocked?: boolean;
  audiobookMetadata?: AudiobookMetadata;
  comicMetadata?: ComicMetadata;
  coverUpdatedOn?: string;
  audiobookCoverUpdatedOn?: string;
  authors?: string[];
  categories?: string[];
  moods?: string[];
  tags?: string[];
  provider?: string;
  providerBookId?: string;
  externalUrl?: string;
  thumbnailUrl?: string | null;
  reviews?: BookReview[];
  titleLocked?: boolean;
  subtitleLocked?: boolean;
  publisherLocked?: boolean;
  publishedDateLocked?: boolean;
  descriptionLocked?: boolean;
  seriesNameLocked?: boolean;
  seriesNumberLocked?: boolean;
  seriesTotalLocked?: boolean;
  isbn13Locked?: boolean;
  isbn10Locked?: boolean;
  asinLocked?: boolean;
  comicvineIdLocked?: boolean;
  goodreadsIdLocked?: boolean;
  hardcoverIdLocked?: boolean;
  hardcoverBookIdLocked?: boolean;
  googleIdLocked?: boolean;
  pageCountLocked?: boolean;
  languageLocked?: boolean;
  amazonRatingLocked?: boolean;
  amazonReviewCountLocked?: boolean;
  goodreadsRatingLocked?: boolean;
  goodreadsReviewCountLocked?: boolean;
  hardcoverRatingLocked?: boolean;
  hardcoverReviewCountLocked?: boolean;
  lubimyczytacIdLocked?: boolean;
  lubimyczytacRatingLocked?: boolean;
  ranobedbIdLocked?: boolean;
  applebooksIdLocked?: boolean;
  smashwordsIdLocked?: boolean;
  ranobedbRatingLocked?: boolean;
  applebooksRatingLocked?: boolean;
  smashwordsRatingLocked?: boolean;
  audibleIdLocked?: boolean;
  audibleRatingLocked?: boolean;
  audibleReviewCountLocked?: boolean;
  applebooksReviewCountLocked?: boolean;
  smashwordsReviewCountLocked?: boolean;
  coverUpdatedOnLocked?: boolean;
  authorsLocked?: boolean;
  categoriesLocked?: boolean;
  moodsLocked?: boolean;
  tagsLocked?: boolean;
  coverLocked?: boolean;
  audiobookCoverLocked?: boolean;
  reviewsLocked?: boolean;
  ageRating?: number | null;
  contentRating?: string | null;
  ageRatingLocked?: boolean;
  contentRatingLocked?: boolean;
  allMetadataLocked?: boolean;

  [key: string]: unknown;
}

export interface MetadataClearFlags {
  title?: boolean;
  subtitle?: boolean;
  publisher?: boolean;
  publishedDate?: boolean;
  description?: boolean;
  seriesName?: boolean;
  seriesNumber?: boolean;
  seriesTotal?: boolean;
  isbn13?: boolean;
  isbn10?: boolean;
  asin?: boolean;
  goodreadsId?: boolean;
  comicvineId?: boolean;
  hardcoverId?: boolean;
  hardcoverBookId?: boolean;
  googleId?: boolean;
  pageCount?: boolean;
  language?: boolean;
  amazonRating?: boolean;
  amazonReviewCount?: boolean;
  goodreadsRating?: boolean;
  goodreadsReviewCount?: boolean;
  hardcoverRating?: boolean;
  hardcoverReviewCount?: boolean;
  lubimyczytacId?: boolean;
  lubimyczytacRating?: boolean;
  ranobedbId?: boolean;
  applebooksId?: boolean;
  smashwordsId?: boolean;
  ranobedbRating?: boolean;
  applebooksRating?: boolean;
  smashwordsRating?: boolean;
  audibleId?: boolean;
  audibleRating?: boolean;
  audibleReviewCount?: boolean;
  applebooksReviewCount?: boolean;
  smashwordsReviewCount?: boolean;
  narrator?: boolean;
  abridged?: boolean;
  boxSet?: boolean;
  authors?: boolean;
  categories?: boolean;
  moods?: boolean;
  tags?: boolean;
  cover?: boolean;
  audiobookCover?: boolean;
  ageRating?: boolean;
  contentRating?: boolean;
}

export interface MetadataUpdateWrapper {
  metadata: BookMetadata;
  clearFlags: MetadataClearFlags;
}

export interface PdfViewerSetting {
  zoom: ZoomType;
  spread: 'off' | 'even' | 'odd';
}

export interface EpubViewerSetting {
  theme: string;
  font: string;
  fontSize: number;
  flow: string;
  lineHeight: number;
  letterSpacing: number;
  spread: string;
  customFontId?: number | null;
}

export interface EbookViewerSetting {
  lineHeight: number;
  justify: boolean;
  hyphenate: boolean;
  maxColumnCount: number;
  gap: number;
  fontSize: number;
  theme: string
  maxInlineSize: number;
  maxBlockSize: number;
  fontFamily: string | null;
  isDark: boolean;
  flow: 'paginated' | 'scrolled';
  tapToTurnPage?: boolean;
}

export interface CbxViewerSetting {
  pageSpread: CbxPageSpread;
  pageViewMode: CbxPageViewMode;
  fitMode: CbxFitMode;
  scrollMode?: CbxScrollMode;
  backgroundColor?: CbxBackgroundColor;
}

export interface BookSetting {
  pdfSettings?: PdfViewerSetting;
  epubSettings?: EpubViewerSetting;
  ebookSettings?: EbookViewerSetting;
  cbxSettings?: CbxViewerSetting;
  newPdfSettings?: NewPdfReaderSetting;

  [key: string]: unknown;
}

export interface BookRecommendation {
  book: Book;
  similarityScore: number;
}

export interface BulkMetadataUpdateRequest {
  bookIds: number[];
  authors?: string[];
  clearAuthors?: boolean;
  publisher?: string;
  clearPublisher?: boolean;
  language?: string;
  clearLanguage?: boolean;
  seriesName?: string;
  clearSeriesName?: boolean;
  seriesTotal?: number | null;
  clearSeriesTotal?: boolean;
  publishedDate?: string | null;
  clearPublishedDate?: boolean;
  genres?: string[];
  clearGenres?: boolean;
  moods?: string[];
  clearMoods?: boolean;
  tags?: string[];
  clearTags?: boolean;
  mergeCategories?: boolean;
  mergeMoods?: boolean;
  mergeTags?: boolean;
  ageRating?: number | null;
  clearAgeRating?: boolean;
  contentRating?: string | null;
  clearContentRating?: boolean;
}

export interface BookDeletionResponse {
  deleted: number[];
  failedFileDeletions: number[];
}

export enum ReadStatus {
  UNREAD = 'UNREAD',
  READING = 'READING',
  RE_READING = 'RE_READING',
  READ = 'READ',
  PARTIALLY_READ = 'PARTIALLY_READ',
  PAUSED = 'PAUSED',
  WONT_READ = 'WONT_READ',
  ABANDONED = 'ABANDONED',
  UNSET = 'UNSET'
}

export interface CreatePhysicalBookRequest {
  libraryId: number;
  isbn?: string;
  title?: string;
  authors?: string[];
  description?: string;
  publisher?: string;
  publishedDate?: string;
  language?: string;
  pageCount?: number;
  categories?: string[];
  thumbnailUrl?: string;
}

export interface BookStatusUpdateResponse {
  bookId: number;
  readStatus: ReadStatus;
  readStatusModifiedTime: string;
  dateFinished?: string;
}

export interface PersonalRatingUpdateResponse {
  bookId: number;
  personalRating?: number;
}

export interface DuplicateDetectionRequest {
  libraryId: number;
  matchByIsbn: boolean;
  matchByExternalId: boolean;
  matchByTitleAuthor: boolean;
  matchByDirectory: boolean;
  matchByFilename: boolean;
}

export interface DuplicateGroup {
  suggestedTargetBookId: number;
  matchReason: string;
  books: Book[];
}

export interface DetachBookFileResponse {
  sourceBook: Book;
  newBook: Book;
}
