# API Documentation

## Key Endpoints
- **Web Interface:** `http://localhost:{SERVER_PORT}` or `https://findmybook.net`
- **Health diagnostics:** `/actuator/health`
- **Container readiness:** `/readyz` when the image-provided probe configuration is active
- **Book API:**
  - `GET /api/books/search?query={keyword}`
  - `GET /api/books/{identifier}`
  - `GET /api/books/{identifier}/similar?limit={n}`
  - `GET /api/covers/{identifier}`
  - `POST /api/covers/{identifier}/ingest`
  - `GET /api/books/ai/content/queue`
  - `POST /api/books/{identifier}/ai/content/stream?refresh={true|false}`
  - `POST /api/books/ai/content/requests/{requestId}/cancel`
  - `GET /api/books/authors/search?query={author}`
- **Page API (Svelte SPA):**
  - `GET /api/pages/home?popularWindow={30d|90d|all}&popularLimit={n}`
  - `GET /api/pages/routes`
  - `GET /api/pages/meta?path={routePath}`
  - `GET /api/pages/og/book/{identifier}`
  - `GET /api/pages/sitemap?view={authors|books}&letter={A-Z|0-9}&page={n}`
  - `GET /api/pages/book/{identifier}/affiliate-links`
  - `GET /api/pages/categories/facets?limit={n}&minBooks={n}`

## Public HTML Route Contract
- Canonical page routes:
  - `/`
  - `/search`
  - `/explore`
  - `/categories`
  - `/book/{identifier}`
  - `/sitemap`
  - `/sitemap/{view}/{letter}/{page}`
  - `/404`
  - `/error`
- Trailing-slash variants of page routes redirect with `308 Permanent Redirect` to the non-slash canonical URL.
- Redirects preserve original query strings (including encoded values and pagination/search params).
- SPA book links may include `bookId` as an optional query parameter (`/book/{identifier}?bookId={canonicalOrExternalId}`) for client-side fallback when slug-only detail lookups return `404`.
- Crawler and API routes are not slash-aliased and remain explicit (`/api/**`, `/robots.txt`, `/sitemap.xml`, `/sitemap-xml/**`).
- Runtime does not serve `/frontend/index.html`; frontend assets are static files only (`/frontend/app.js`, `/frontend/app.css`, icons, manifest).

## Error Response Contract
- MVC exception flows use RFC 9457 Problem Details (`application/problem+json`) via Spring Boot/Spring MVC global handling.
- Fallback `/error` handling remains centralized in Spring Boot’s global error endpoint.
- HTML error rendering is centralized through the shared SPA shell metadata pipeline.
- `POST /api/theme` invalid payloads return `400 application/problem+json`.
- `GET /r/{source}/{externalId}` returns `404 application/problem+json` when `source` is unsupported.
- `GET /sitemap-xml/books/{page}.xml` and `GET /sitemap-xml/authors/{page}.xml` return `404` when page is out of range; default content negotiation emits RFC 9457 Problem Details for the error body.
- Admin endpoint validation/runtime failures return typed Problem Details (`400`/`500`) instead of ad-hoc text error bodies.

## Search API Contract
- `GET /api/books/search` supports:
  - `query` (required)
  - `startIndex` (default `0`; **zero-based absolute offset**, not a one-based page number)
  - `maxResults` (default `12`)
  - `orderBy` (default `relevance`; supported values: `relevance`, `newest`, `title`, `author`)
  - `publishedYear` (optional integer year filter)
  - `coverSource` (default `ANY`)
  - `resolution` (default `ANY`)
- `GET /api/books/{identifier}` and `GET /api/books/slug/{slug}` support:
  - `viewWindow` (optional, one of `30d`, `90d`, `all`)
  - Invalid `viewWindow` returns `400 Bad Request`.
- `GET /api/books/{identifier}/similar` supports:
  - `limit` (optional; defaults `5`)
  - Returns recommendation-card DTOs for the canonical book/work cluster.
  - Runtime behavior:
    - First checks persisted book similarity embedding neighbors for the active model/profile/source/input contract and returns them in vector rank.
    - During an embedding contract backfill, if active rows cannot fill the requested limit, it may serve the previous same-profile section-fusion vector contract rather than dropping immediately to recommendation rows.
    - When embedding rows are unavailable, it checks persisted recommendation rows. A database query timeout returns `503 Service Unavailable` instead of starting recommendation regeneration.
    - If active rows are missing/stale, it triggers recommendation regeneration and then returns refreshed cards when available.
    - If regeneration cannot immediately persist refreshed cards, it may return older persisted rows as an explicit fallback.
    - The source book is also enqueued for hash-driven similarity embedding refresh; this side effect does not change the response shape.
- Unsupported `orderBy` values return `400 Bad Request`.
- Response includes deterministic pagination metadata plus `queryHash` for realtime routing.
- For relevance searches, exact title, title-and-author, and evidenced author matches precede unrelated results, regardless of cover tier. Unscored direct provider matches retain provider order.
- Other search results and explicit sorts apply cover tier first:
  - color covers first,
  - grayscale covers after color,
  - no-cover entries last.
- Within each cover tier, a recency bias favors more recently published books
  as a tiebreaker when other ranking signals (relevance, source, match type)
  are equal.
- `GET /api/books/{identifier}` and search hit payloads include canonical description fields:
  - `description` (legacy string; retained for backward compatibility)
  - `descriptionContent` (backend-formatted source of truth):
    - `raw: string | null` (original provider/database value)
    - `format: "HTML" | "MARKDOWN" | "PLAIN_TEXT" | "UNKNOWN"`
    - `html: string` (sanitized deterministic HTML for rendering)
    - `text: string` (plain text for snippets and metadata)
- `GET /api/books/{identifier}` also includes optional AI content metadata:
  - `aiContent` (nullable object)
    - `summary: string`
    - `readerFit: string`
    - `keyThemes: string[]`
    - `version: number | null`
    - `generatedAt: ISO-8601 datetime | null`
    - `model: string | null`
    - `provider: string | null`
- Unknown `GET /api/books/{identifier}` lookups return `404 application/problem+json`
  (RFC 9457 Problem Details).
- Successful `GET /api/books/{identifier}` and `GET /api/books/slug/{slug}` responses append a
  `recent_book_views` event used by recently viewed and rolling view analytics.
- When `viewWindow` is requested, detail payloads include:
  - `viewMetrics` (nullable object)
    - `window: "30d" | "90d" | "all"`
    - `totalViews: number`

## Cover API Contract
- `GET /api/covers/{identifier}`
  - Returns resolved cover metadata for the canonical book:
    - `bookId`, `requestedSourcePreference`, `cover`, `coverUrl`, `preferredUrl`, `fallbackUrl`
  - Unknown identifiers return `404 application/problem+json`.
- `POST /api/covers/{identifier}/ingest`
  - Purpose:
    - Persist a browser-fetched cover image into S3 and canonical cover metadata. Automatic relay skips server-managed provider hosts (Open Library, Google Books).
  - Request content type:
    - `multipart/form-data`
  - Required fields:
    - `image` (binary image payload fetched by the browser)
    - `sourceUrl` (exact rendered URL the browser fetched bytes from)
  - Optional fields:
    - `source` (provider hint, for example `GOOGLE_BOOKS`)
  - Validation rules:
    - `sourceUrl` must be an allowlisted external cover host.
    - `sourceUrl` must match one of the book’s current resolved cover candidates.
    - Image must pass server-side processing/rejection rules.
  - Successful response:
    - `200 application/json`
    - Payload: `{ bookId, storedCoverUrl, storageKey, source, width, height, highResolution }`
  - Error responses:
    - `400` for invalid/mismatched `sourceUrl` or invalid multipart payload.
    - `404` when the book identifier cannot be resolved.
    - `413` when processed image exceeds configured upload limits.
    - `422` when image processing rejects the payload as non-usable cover content.
    - `503` when S3 upload runtime configuration is unavailable.

## Book AI Content Streaming Contract
- `GET /api/books/ai/content/queue`
  - Response fields:
    - `running: number`
    - `pending: number` (foreground + background combined)
    - `maxParallel: number`
    - `available: boolean`
    - `environmentMode: string` (`development`, `production`, or `test`)
  - Queue semantics:
    - `AI_DEFAULT_MAX_PARALLEL` is the global concurrency cap and is coerced to the supported range
      `2..20`, ensuring capacity for at least one reserved foreground execution slot.
    - Background ingestion may occupy at most `maxParallel - 1` slots, so it can never consume the
      reserved foreground capacity. Foreground work may borrow every idle slot up to `maxParallel`.
    - Foreground tasks are selected before new background tasks; priority ordering is preserved
      within each lane.
    - `running` and `pending` aggregate both lanes.
    - Background enqueue is capped by `APP_AI_QUEUE_BACKGROUND_MAX_PENDING` (default `100`).
- `POST /api/books/{identifier}/ai/content/stream`
  - Query params:
    - `refresh` (`false` by default; when `false`, cached Postgres AI snapshot is returned when present)
  - Response content type:
    - `text/event-stream`
  - Response headers:
    - `X-Book-AI-Request-Id`: opaque queue task ID, set before the first SSE event so clients can
      cancel after receiving headers even when `queued` has not yet been parsed.
  - SSE events:
    - `queued`: `{ requestId, position, running, pending, maxParallel }`
      - `requestId` is an opaque identifier for this generation attempt and equals the queue task ID.
    - `queue`: periodic queue position update while pending
    - `started`: `{ running, pending, maxParallel, queueWaitMs }`
    - `message_start`: `{ id, model, apiMode }`
    - `message_delta`: `{ delta }`
      - The service buffers provider output and emits the complete validated payload only after
        persistence succeeds, so failed or retried generations never expose partial content.
    - `message_done`: `{ message }`
    - `done`: `{ message, aiContent }` where `aiContent` matches the `book.aiContent` contract
    - `error`: `{ error, code, retryable }`
      - An exhausted stream admission rate limit returns a terminal `queue_busy` event with
        `retryable: true` in an HTTP `200 text/event-stream` response. The request does not
        enter the generation queue; clients can retry later through the normal stream endpoint.
      - Queue wait ends with `queue_busy` after at most ten minutes. After `started`, the
        `stream_timeout` generation-and-delivery deadline lasts four minutes thirty seconds, so
        queued work cannot consume that budget.
      - Cancellation and persistence share one atomic commitment boundary. Cancellation that claims
        first prevents a new AI-content version; persistence that claims first completes its insert,
        while the closed stream suppresses any later delivery.
      - `code` is a non-empty machine-readable token owned by the backend SSE contract. Clients
        preserve unknown future values instead of replacing them with a generic failure.
      - Description enrichment distinguishes insufficient source content (`description_too_short`),
        provider failure (`enrichment_failed`), local admission denial (`local_rate_limited`), and
        an open local provider circuit (`local_circuit_open`).
- `POST /api/books/ai/content/requests/{requestId}/cancel`
  - Sends no request body and returns `204 No Content`.
  - Cancels pending or running generation through the same terminal owner used by SSE disconnects,
    including model cancellation, queue interruption, and timer cleanup.
  - Unknown, already-terminal, and active request IDs all return the same `204` response so the
    endpoint does not disclose in-memory request state.

## Search Pagination
- The `/api/books/search` endpoint defaults to 12 results per page.
- Route-level UI query params may use `page=1,2,3...`; clients must convert with:
  - `startIndex = (page - 1) * maxResults`
  - `page = floor(startIndex / maxResults) + 1`
- The backend search API itself is offset-based and does not use Spring Data `Pageable`/`PageRequest`.
- Returns cursor metadata: `hasMore`, `nextStartIndex`, `prefetchedCount`.
- Each canonical query/filter/page-size combination builds one bounded, immutable ordered candidate snapshot from offset zero.
- Later offsets slice that same snapshot, so totals and ordering remain stable for the snapshot's two-minute TTL even when realtime persistence changes Postgres.
- The snapshot loads one bounded candidate universe before slicing pages: Postgres and Open Library may contribute up to 200 candidates. Explicit title-and-author or author matches can resolve relevance queries from Postgres; title-only queries consult the primary provider to disambiguate works with different authors. A direct primary match skips Google; otherwise Google secondary supplementation is limited to one 40-result provider page. Open Library stops after a short page instead of requesting past exhaustion. Necessary provider failures fail the search rather than caching incomplete results.
- Realtime notifications publish the completed snapshot; they do not start another provider search or reorder the browser's relevance results.
- Physical Open Library exchanges share one bounded admission worker and the existing one-exchange-per-two-seconds quota. Up to 32 exchanges can wait before quota reservation, rather than competing for the next period. Cancelled provider subscriptions do not dispatch queued exchanges; an active permit wait finishes before the next reservation. Work-detail and ISBN-edition lookups spend one 3-second budget on admission plus the exchange: a lookup still queued when it expires is a local shed, logged as one warning without a stack trace while the parsed search book is kept, and only a slow Open Library response after admission is reported as a provider failure. Shared snapshots keep their existing load lifecycle. Overload and provider failures remain explicit.
- Cold snapshot admission allows at most four concurrent loads and thirty new query snapshots per minute; excess unique-query bursts return HTTP `429` instead of consuming unbounded database or provider capacity.
- Web UI caches up to six prefetched pages in-memory.

## SPA Page Payload Contracts
- `GET /api/pages/home`
  - Query params:
    - `popularWindow` (optional; `30d`, `90d`, `all`; default `30d`)
    - `popularLimit` (optional; defaults `8`, maximum `24`)
  - Response fields:
    - `currentBestsellers: BookCard[]`
    - `recentBooks: BookCard[]`
    - `popularBooks: BookCard[]`
    - `popularWindow: string`
    - `BookCard` includes: `id`, `slug`, `title`, `authors`, `cover_url`, `cover_s3_key`,
      `fallback_cover_url`, `average_rating`, `ratings_count`, `tags`, `cover_grayscale`,
      `published_date` (ISO-8601 date or null).
  - Side effect:
    - Each request appends a `page_view_events` row with `page_key = "homepage"`.
  - `popularBooks` reads a ranking the server recomputes for every window at startup and every 15 minutes, so it can trail live views by up to 15 minutes. A request aggregates view events itself only when its window has no ranking yet or the ranking is over an hour old because refreshes keep failing.
  - Home payload enforces cover-bearing cards only:
    - Placeholder/null-equivalent cover values are excluded.
    - Grayscale covers are excluded.
    - All home sections (`currentBestsellers`, `recentBooks`, `popularBooks`) emit color covers only.
- `GET /api/pages/meta?path={routePath}`
  - Query params:
    - `path` (required route path, for example `/`, `/search`, `/book/the-hobbit`)
    - Missing/blank `path` returns `400 application/problem+json` (RFC 9457 Problem Details).
  - Response fields:
    - `title`, `description`, `canonicalUrl`, `keywords`, `ogImage`, `robots`
    - `openGraphType` (for example `website` or `book`)
    - `openGraphProperties: Array<{ property, content }>` (route-specific OG extensions such as `book:*`)
    - `structuredDataJson` (JSON-LD payload for route rich-result metadata)
    - `statusCode` (semantic route status for head/error handling in SPA)
  - Book routes return an absolute dynamic `ogImage` URL:
    - `https://findmybook.net/api/pages/og/book/{identifier}`
    - The image endpoint returns `image/png` at `1200x630`.
  - Book metadata title/description behavior:
    - Prefer current `book_seo_metadata` row values when present.
    - Otherwise fallback to existing route metadata logic:
      - title generated from canonical book title
      - description generated from canonical description text and truncated by `app.seo.max-description-length` (default `160`).
  - Special routes:
    - `path=/error` returns error metadata with `statusCode=500`.
- `GET /api/pages/routes`
  - Response fields:
    - `version: number`
    - `publicRoutes: Array<{ name, matchType, pattern, paramNames, defaults, allowedQueryParams, canonicalPathTemplate }>`
    - `passthroughPrefixes: string[]`
  - Contract purpose:
    - Defines route matching/canonical behavior once on the backend.
    - The SPA router consumes the same manifest (embedded at shell render time and available from this endpoint).
- `GET /api/pages/og/book/{identifier}`
  - Purpose:
    - Returns crawler-safe dynamic OpenGraph image bytes for book detail routes.
  - Response:
    - `200 image/png`
    - `Cache-Control: public, max-age=86400, s-maxage=86400, stale-while-revalidate=3600`
    - Body is a branded `1200x630` PNG using the canonical book cover + route text overlays.
  - Fallback behavior:
    - Unknown identifiers return a branded fallback PNG (still `200 image/png`) to avoid broken social previews.
- `GET /api/pages/sitemap`
  - Query params:
    - `view` (`authors` or `books`, default `authors`)
    - `letter` (bucket `A-Z` or `0-9`)
    - `page` (1-indexed)
  - Response fields:
    - `viewType`, `activeLetter`, `pageNumber`, `totalPages`, `totalItems`, `letters`, `baseUrl`
    - `books: SitemapBookPayload[]` (books view)
    - `authors: SitemapAuthorPayload[]` (authors view)
- `GET /api/pages/book/{identifier}/affiliate-links`
  - Returns a `Record<string, string>` of retailer label -> URL
  - Unknown identifiers return `404 application/problem+json` (RFC 9457 Problem Details).
- `GET /api/pages/categories/facets`
  - Query params:
    - `limit` (optional, defaults `24`, max `200`)
    - `minBooks` (optional, defaults `1`, minimum `0`)
  - Response fields:
    - `genres: Array<{ name: string, bookCount: number }>`
    - `generatedAt: string` (ISO timestamp)
    - `limit: number`
    - `minBooks: number`

## Realtime Search Updates (WebSocket)
- STOMP endpoint: `/ws`
- Topic for progress: `/topic/search/{queryHash}/progress`
- Legacy incremental-result topic: `/topic/search/{queryHash}/results`; completed snapshots do not publish additional candidates here.
- The `queryHash` is returned by `/api/books/search` and should be used as the subscription key.
- Progress announces `COMPLETE` after the canonical snapshot is assembled. It does not launch provider searches, change snapshot membership, or report a separate provider lifecycle. The HTTP search response owns results and failures.

## External Book Provider Contracts (Top 4 Public APIs)
- **Google Books Volumes Search API**
  - Endpoint: `GET https://www.googleapis.com/books/v1/volumes`
  - Required/important params: `q`, `startIndex`, `maxResults` (`<=40`), `orderBy` (`relevance|newest`), `projection`, `langRestrict`
  - Pagination basis: `startIndex` is a zero-based absolute offset.
  - Notes: `orderBy` accepts only `relevance` or `newest`; unsupported values must be normalized server-side.
- **Open Library Search API**
  - Endpoint: `GET https://openlibrary.org/search.json`
  - Required/important params: `q`, `mode=everything`, `offset` or `page`, `limit`, `fields`; optional `sort` facet when provider sorting is requested
  - Pagination basis: `offset` is zero-based; `page` is one-based.
  - Access: findmybook calls Open Library anonymously, within its one-request-per-second anonymous limit. It never sends a contact email or asks Open Library for a higher limit; the owner ruled that out permanently on 2026-12-09.
  - Notes: backend search uses OpenLibrary web-style query semantics (`q` + `mode=everything`) with explicit fields (`key,title,author_name,isbn,cover_i,first_publish_year,number_of_pages_median,subject,publisher,language,first_sentence`); `orderBy=newest` maps to Open Library `sort=new`, while unsupported provider sort facets are handled by backend re-sorting.
- **Open Library Books API**
  - Endpoint: `GET https://openlibrary.org/api/books`
  - Required/important params: `bibkeys`, `format=json`, `jscmd=data|details`
  - Notes: use this for ISBN-centric hydration when search result docs need richer edition metadata.
- **Open Library Covers API**
  - Endpoint pattern: `https://covers.openlibrary.org/b/{idType}/{id}-{size}.jpg`
  - Identifiers: `idType` in `isbn|olid|id`; sizes `S|M|L`
  - Notes: treat this as a cover-only endpoint and pair with search/details APIs for bibliographic fields.

## External Fallback Ordering (Synchronous Search)
- Open Library is the primary fallback provider for synchronous search windows.
- Google Books is the secondary fallback provider, consulted after Open Library when the requested search window still underfills, or for relevance queries without a direct primary match (to preserve primary-provider order across persisted duplicates).
- Fallback evaluation is offset-window aware: page-2+ requests use the same offset-based search contract (`startIndex`/`maxResults`) and can still receive external supplementation when needed.
- Combined external candidates are deduplicated before persistence and response assembly.

## Admin API
Admin endpoints require HTTP Basic Authentication.
- **Username:** `admin`
- **Password:** Set via `APP_ADMIN_PASSWORD`

- `POST /admin/backfill/covers`
  - Query params:
    - `mode` (`missing`, `grayscale`, `rejected`; default `missing`)
    - `limit` (default `100`, clamped to `1..10000`)
  - Response:
    - `202 Accepted` text acknowledgement when backfill starts
    - `409 Conflict` when a run is already active
- `GET /admin/backfill/covers/status`
  - Response fields:
    - `totalCandidates`, `processed`, `coverFound`, `noCoverFound`, `running`
    - `currentBookId`, `currentBookTitle`, `currentBookIsbn`
    - `currentBookAttempts: Array<{ source, outcome, detail, attemptedAt }>`
    - `lastCompletedBookId`, `lastCompletedBookTitle`, `lastCompletedBookIsbn`
    - `lastCompletedBookFound`
    - `lastCompletedBookAttempts: Array<{ source, outcome, detail, attemptedAt }>`
  - Notes:
    - `outcome` values are `SUCCESS`, `NOT_FOUND`, `FAILURE`, `SKIPPED`.
    - `currentBookId` is retained for compatibility with existing polling clients.
- `POST /admin/trigger-cache-warming`
  - Triggers the book cache warming scheduler immediately.
  - Response:
    - `200 OK` with plain-text acknowledgement.
- `GET /admin/s3-cleanup/dry-run`
  - Scans S3 book-cover keys and reports orphaned or flagged entries without modifying data.
  - Query params:
    - `prefix` (optional): S3 key prefix to limit scan scope
    - `limit` (optional, default `100`): max keys to scan
  - Response:
    - `200 OK` with summary of flagged keys, orphan counts, and sample paths.
- `POST /admin/s3-cleanup/move-flagged`
  - Moves flagged S3 book-cover keys to a quarantine prefix.
  - Query params:
    - `prefix` (optional): S3 key prefix to limit scope
    - `limit` (optional, default `100`): max keys to process
    - `quarantinePrefix` (optional): target prefix for quarantined keys
  - Response:
    - `200 OK` with summary of moved keys.
    - `500 Internal Server Error` on failure.
- `GET /admin/circuit-breaker/status`
  - Returns the current state of all Resilience4j circuit breakers.
  - Response:
    - `200 OK` with JSON circuit breaker state map.
- `POST /admin/trigger-nyt-bestsellers`
  - Triggers NYT ingest processing.
  - Query params:
    - `publishedDate` (optional, format `yyyy-MM-dd`): force ingest for one historical NYT publication date.
    - `rerunAll` (optional, default `false`): rerun all historical NYT publication dates currently present in `book_collections`.
  - Notes:
    - `rerunAll=true` cannot be combined with `publishedDate`.
    - `rerunAll=true` is intended for metadata backfills/upserts on existing canonical NYT books and related join/tag/external-id rows.
  - Response:
    - `200 OK` with plain-text acknowledgement when the ingest trigger succeeds.
    - `400 Bad Request` when NYT processing is disabled/rejected.
- `POST /admin/trigger-recommendation-refresh`
  - Triggers a full recommendation-cache refresh by extending `book_recommendations.expires_at` for all rows.
  - Response:
    - `200 OK` with plain-text summary (`totalRows`, `activeBefore`, `refreshedRows`, `activeAfter`, `ttlDays`).
    - `500 Internal Server Error` when refresh fails.
- `POST /admin/trigger-weekly-refresh`
  - Triggers the weekly catalog orchestrator immediately.
  - Runtime behavior:
    - Runs NYT ingest phase.
    - Runs recommendation-cache refresh phase.
    - Logs `ERROR` and returns failure when any phase throws.
  - Response:
    - `200 OK` with plain-text summary (`nytTriggered`, `recommendationTriggered`, optional recommendation row stats).
    - `500 Internal Server Error` when any phase fails.

### Example Request
```bash
curl -u admin:$APP_ADMIN_PASSWORD -X POST "http://localhost:${SERVER_PORT}/admin/s3-cleanup/move-flagged?limit=100"
```
