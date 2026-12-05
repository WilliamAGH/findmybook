/**
 * Search configuration constants, type aliases, and pure helper functions
 * shared across SearchPage and its extracted child components.
 */

export const PAGE_SIZE = 12;
export const PREFETCH_WINDOW_SIZE = 5;
export const CATEGORY_FACET_LIMIT = 24;
export const CATEGORY_MIN_BOOKS = 1;

export const COVER_OPTIONS = ["ANY", "GOOGLE_BOOKS", "OPEN_LIBRARY", "LONGITOOD"] as const;
export const RESOLUTION_OPTIONS = ["ANY", "HIGH_ONLY", "HIGH_FIRST"] as const;
export const SORT_OPTIONS = ["relevance", "title", "author", "newest"] as const;
export type SortOption = (typeof SORT_OPTIONS)[number];

export const SORT_LABELS: Record<SortOption, string> = {
  relevance: "Most Relevant",
  title: "Title A–Z",
  author: "By Author",
  newest: "Newest First",
};

export type CoverOption = (typeof COVER_OPTIONS)[number];
export type ResolutionOption = (typeof RESOLUTION_OPTIONS)[number];
export type TimeWindow = "30d" | "90d" | "all";

export function parsePositiveNumber(value: string | null, fallback: number): number {
  if (!value) return fallback;
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed >= 1 ? parsed : fallback;
}

/**
 * Convert a one-based UI page value into the API's zero-based absolute start index.
 */
export function startIndexFromPage(page: number, pageSize: number): number {
  const safePage = Number.isFinite(page) && page >= 1 ? Math.trunc(page) : 1;
  const safePageSize = Number.isFinite(pageSize) && pageSize >= 1 ? Math.trunc(pageSize) : PAGE_SIZE;
  return (safePage - 1) * safePageSize;
}

/**
 * Convert the API's zero-based start index into a one-based UI page value.
 */
export function pageFromStartIndex(startIndex: number, pageSize: number): number {
  const safeStartIndex = Number.isFinite(startIndex) && startIndex >= 0 ? Math.trunc(startIndex) : 0;
  const safePageSize = Number.isFinite(pageSize) && pageSize >= 1 ? Math.trunc(pageSize) : PAGE_SIZE;
  return Math.floor(safeStartIndex / safePageSize) + 1;
}

export function parseEnumParam<T extends string>(
  params: URLSearchParams, key: string, options: readonly T[], fallback: T,
): T {
  const raw = params.get(key) ?? fallback;
  return options.find((option) => option === raw) ?? fallback;
}

export function dedupeGenres(rawGenres: string[]): string[] {
  const deduped = new Set<string>();
  for (const rawGenre of rawGenres) {
    const trimmed = rawGenre.trim();
    if (trimmed.length > 0) deduped.add(trimmed);
  }
  return Array.from(deduped);
}

export function categoryQueryFromGenres(genres: string[]): string {
  return genres.join(" OR ");
}

export function computeTotalPages(
  totalResults: number, hasMore: boolean, currentPage: number, pageSize: number,
): number {
  const fromTotal = Math.max(1, Math.ceil(totalResults / pageSize));
  return hasMore ? Math.max(fromTotal, currentPage + 1) : fromTotal;
}

/** Page count up to which every page number is listed without ellipses. */
const MAX_PAGES_WITHOUT_ELLIPSIS = 7;
/** Current page beyond which a leading ellipsis follows page 1. */
const LEADING_ELLIPSIS_AFTER_PAGE = 3;

export function paginationRange(currentPage: number, total: number): (number | "ellipsis")[] {
  if (total <= MAX_PAGES_WITHOUT_ELLIPSIS) return Array.from({ length: total }, (_, i) => i + 1);
  const pages: (number | "ellipsis")[] = [1];
  if (currentPage > LEADING_ELLIPSIS_AFTER_PAGE) pages.push("ellipsis");
  const start = Math.max(2, currentPage - 1);
  const end = Math.min(total - 1, currentPage + 1);
  for (let i = start; i <= end; i++) pages.push(i);
  if (currentPage < total - 2) pages.push("ellipsis");
  pages.push(total);
  return pages;
}
