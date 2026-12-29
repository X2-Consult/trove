import {BOOK_FORMAT_LABELS, fileSizeRanges, matchScoreRanges, pageCountRanges, ratingOptions10, ratingRanges} from './book-filter/book-filter.config';

export class FilterLabelHelper {
  private static readonly FILTER_TYPE_MAP: Record<string, string> = {
    author: 'Author',
    category: 'Genre',
    series: 'Series',
    publisher: 'Publisher',
    readStatus: 'Read Status',
    personalRating: 'Personal Rating',
    publishedDate: 'Year Published',
    matchScore: 'Metadata Match Score',
    language: 'Language',
    bookType: 'File Format',
    shelfStatus: 'Shelf Status',
    fileSize: 'File Size',
    pageCount: 'Page Count',
    amazonRating: 'Amazon Rating',
    goodreadsRating: 'Goodreads Rating',
    hardcoverRating: 'Hardcover Rating',
    ranobedbRating: 'Ranobedb Rating',
    applebooksRating: 'Apple Books Rating',
    smashwordsRating: 'Smashwords Rating',
    mood: 'Mood',
    tag: 'Tag',
  };

  static getFilterTypeName(filterType: string): string {
    return this.FILTER_TYPE_MAP[filterType] || this.capitalize(filterType);
  }

  static getFilterDisplayValue(filterType: string, value: string | number): string {
    const numericValue = typeof value === 'string' ? Number(value) : value;

    switch (filterType.toLowerCase()) {
      case 'filesize': {
        const fileSizeRange = fileSizeRanges.find(r => r.id === numericValue);
        if (fileSizeRange) return fileSizeRange.label;
        return String(value);
      }

      case 'pagecount': {
        const pageCountRange = pageCountRanges.find(r => r.id === numericValue);
        if (pageCountRange) return pageCountRange.label;
        return String(value);
      }

      case 'matchscore': {
        const matchScoreRange = matchScoreRanges.find(r => r.id === numericValue);
        if (matchScoreRange) return matchScoreRange.label;
        return String(value);
      }

      case 'personalrating': {
        const personalRating = ratingOptions10.find(r => r.id === numericValue);
        if (personalRating) return personalRating.label;
        return String(value);
      }

      case 'amazonrating':
      case 'goodreadsrating':
      case 'hardcoverrating': {
        const ratingRange = ratingRanges.find(r => r.id === numericValue);
        if (ratingRange) return ratingRange.label;
        return String(value);
      }

      case 'booktype':
        return BOOK_FORMAT_LABELS[String(value)] ?? String(value);

      case 'publisheddate': {
        // A range of years: "2001..2010" is 2001–2010; an open end ("*") is "or later" or "or earlier".
        const [from, to] = String(value).split('..').map(part => part.trim());
        if (to === undefined) return String(value);
        if (from === '*' || from === '') return `≤ ${to}`;
        if (to === '*' || to === '') return `≥ ${from}`;
        return `${from}–${to}`;
      }

      default:
        return String(value);
    }
  }

  private static capitalize(str: string): string {
    return str.charAt(0).toUpperCase() + str.slice(1);
  }
}
