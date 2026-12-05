import { getJson } from "$lib/services/http";
import type { TimeWindow } from "$lib/services/searchConfig";
import {
  type HomeContent,
  type Sitemap,
  type CategoryFacets,
  type PageMetadata,
  type RouteManifest,
  HomeContentSchema,
  SitemapSchema,
  CategoryFacetsSchema,
  PageMetadataSchema,
  RouteManifestSchema,
} from "$lib/validation/schemas";

export interface HomePayloadRequestOptions {
  popularWindow?: TimeWindow;
  popularLimit?: number;
  recordView?: boolean;
}

export function getHomePagePayload(options: HomePayloadRequestOptions = {}): Promise<HomeContent> {
  const url = new URL("/api/pages/home", window.location.origin);
  if (options.popularWindow) {
    url.searchParams.set("popularWindow", options.popularWindow);
  }
  if (typeof options.popularLimit === "number") {
    url.searchParams.set("popularLimit", String(options.popularLimit));
  }
  if (typeof options.recordView === "boolean") {
    url.searchParams.set("recordView", String(options.recordView));
  }
  return getJson(`${url.pathname}${url.search}`, HomeContentSchema, "getHomePagePayload");
}

export function getSitemapPayload(viewType: "authors" | "books", letter: string, pageNumber: number): Promise<Sitemap> {
  const url = new URL("/api/pages/sitemap", window.location.origin);
  url.searchParams.set("view", viewType);
  url.searchParams.set("letter", letter);
  url.searchParams.set("page", String(pageNumber));
  return getJson(`${url.pathname}${url.search}`, SitemapSchema, "getSitemapPayload");
}

export function getCategoryFacets(limit = 24, minBooks = 1): Promise<CategoryFacets> {
  const url = new URL("/api/pages/categories/facets", window.location.origin);
  url.searchParams.set("limit", String(limit));
  url.searchParams.set("minBooks", String(minBooks));
  return getJson(`${url.pathname}${url.search}`, CategoryFacetsSchema, "getCategoryFacets");
}

export function getPageMetadata(path: string): Promise<PageMetadata> {
  const url = new URL("/api/pages/meta", window.location.origin);
  url.searchParams.set("path", path);
  return getJson(`${url.pathname}${url.search}`, PageMetadataSchema, "getPageMetadata");
}

export function getRouteManifest(): Promise<RouteManifest> {
  return getJson("/api/pages/routes", RouteManifestSchema, "getRouteManifest");
}
