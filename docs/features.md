# Features & Operations

## UML Diagram
See [UML README](../src/main/resources/uml/README.md).

## Public Web Rendering
- Public HTML routes (`/`, `/search`, `/explore`, `/categories`, `/book/*`, `/sitemap`, `/sitemap/*`, `/404`, `/error`) are server-owned and render a server-generated SPA shell.
- The shell includes server-side SEO metadata (title, description, canonical, OpenGraph, Twitter) and hydrates the Svelte frontend.
- Book detail routes (`/book/{slug}`) emit route-specific Book JSON-LD (`@type: Book`) and OpenGraph `book:*` properties (`book:isbn`, `book:release_date`, `book:tag`) when source data is available.
- Book detail title/description metadata resolves from versioned `book_seo_metadata` rows first; when no current row exists, metadata falls back to legacy title generation and truncated book-description logic.
- Book detail routes now publish dynamic OpenGraph image URLs (`/api/pages/og/book/{identifier}`) that render branded 1200x630 PNG cards with the canonical cover image + route text overlays.
- `GET /api/pages/meta` returns full route metadata for SPA transitions, including `robots`, `openGraphType`, `openGraphProperties`, and `structuredDataJson` so client-side navigation preserves crawler-facing tags.
- The shell also embeds the backend route manifest (`window.__FMB_ROUTE_MANIFEST__`), and the same contract is exposed by `GET /api/pages/routes` for SPA bootstrap.
- SPA navigation now writes typed history state for each in-app transition so the book detail back action returns to the exact prior route state (including active filters/pagination) instead of reconstructing a generic search URL.
- Search result links now include a `bookId` query hint (`/book/{slug}?bookId={id}`) so book detail pages can retry canonical API lookups by ID when slug-only lookups temporarily fail.
- Reader's Guide generation collects Open Library and Google Books description enrichment independently within one shared eight-second deadline, retaining either provider's completed results when the other fails or stalls, before returning a terminal `description_too_short` stream error if a successful collection leaves the description ineligible. If every attempted provider fails, generation retains the enrichment failure. In production, the panel renders the backend's safe terminal error message, hides Refresh for non-retryable eligibility results, and retains Refresh for retryable generation failures. Background ingestion treats that eligibility result as a Reader's Guide skip and continues SEO metadata generation.
- Reader's Guide generation buffers model output until strict validation and persistence complete; retries never replay partial provider output to the browser.
- The Reader's Guide prompt requires source qualifiers to remain intact so limited claims are not rewritten as universal claims.
- Trailing-slash variants of page routes permanently redirect (`308`) to the canonical non-slash path with query strings preserved.
- Non-HTML crawler endpoints remain explicit and unchanged (`/book/isbn*`, `/sitemap.xml`, `/sitemap-xml/*`, `/robots.txt`).
- Static fallback HTML at `/frontend/index.html` is not served; only backend controllers provide public HTML entrypoints.

## Book SEO Metadata Pipeline

- Canonical book upserts enqueue background AI work on the central AI queue for:
  - Reader's Guide (`book_ai_content`)
  - SEO title/description (`book_seo_metadata`)
  Both stages use the same description-enrichment failure classification. Background completion retains recognized failures from both stages and logs expected enrichment failures at WARN; unexpected generation and SEO metadata persistence failures remain ERROR-level failures.
- SEO rows are versioned per book (`version_number`) with a single `is_current=true` row.
- Prompt-hash checks skip regeneration when effective model prompt inputs are unchanged.
- Manual backfill script:
  - `scripts/BackfillBookAiSeoMetadata.java <bookIdentifier> [--force]`
  - Identifier supports UUID, slug, or ISBN.

## Book Similarity Embeddings

- Book similarity uses section-fused embeddings rather than a single flattened text prompt.
- The canonical profile contract lives at `src/main/resources/similarity/book-similarity-profiles.json` and owns only active profile, section order, and weights.
- Section embeddings are cached in `book_embedding_sections` by model/input-contract key, section key, input format, and input hash.
- The embedding client preserves array batching for parallel gateway slots, but splits any oversized section into bounded per-item chunks before calling the provider and fuses those chunk vectors back into the cached section embedding.
- Fused searchable vectors are stored in `book_similarity_vectors` with `source_text`, `source_json`, `source_hash`, `model_version`, and `qwen_4b_fp16 halfvec(2560)` so each result is reproducible and pgvector HNSW cosine search remains available. The `model_version` includes the active embedding chunking and source-text contracts so limit changes enqueue a real backfill instead of reusing stale vectors.
- The nearest-neighbor query supplies the anchor vector as a scalar subquery so `idx_book_similarity_vectors_qwen_hnsw` can return rows in distance order without sorting every stored vector. It uses pgvector 0.8.0 or later for strict iterative scanning. The index search is approximate and can return fewer matches than requested when filtering excludes candidates. A query deadline prevents slow vector reads and lock waits from holding a pooled connection for the lifetime of the HTTP request.
- Refresh is hash-driven: if the rendered source contract hash matches the stored `source_hash`, the book is current; otherwise section cache misses are embedded and the fused vector row is replaced.
- Similar-book requests enqueue demand refreshes, and a lightweight `@Scheduled` catch-up pass continuously enqueues bounded missing/stale batches through the central AI queue.
- Manual bounded backfill:
  - `make book-similarity-backfill SIMILARITY_LIMIT=250`
  - `make book-similarity-anchor BOOK_IDENTIFIER=<uuid-or-slug-or-isbn>`

## Sitemap Generation
XML book pages select their bounded canonical-book page before aggregating joined-data `lastmod` timestamps, preventing one crawler request from materializing and sorting the complete change-event history.

The scheduled refresh checks dataset fingerprints and invalidates stale sitemap caches before warming listings and building the uploaded snapshot. Updated titles, slugs, and newly added books therefore reach the snapshot in the same refresh cycle. There is no manual sitemap-update HTTP endpoint.

## S3 to Postgres Backfill
CLI migration flags were removed from application startup. The runtime now fails fast when
`--migrate.s3.books` or `--migrate.s3.lists` are provided.

Use manual SQL migration scripts and controlled data-loading steps instead of boot-time flags.

- SQL migration assets: `frontend/scripts/backfill_cover_metadata.sql`, `migrations/`, and `src/main/resources/schema.sql`.
- Schema module layout: `src/main/resources/schema.sql` is the orchestrator entrypoint and includes the ordered canonical modules under `migrations/`.
- Data hygiene guardrails are consolidated into canonical table migrations: `migrations/10_books.sql` (book title cleanup + constraints), `migrations/14_book_authors_join.sql` (author cleanup + join dedupe + constraints), `migrations/20_book_tag_assignments.sql` (tag/assignment canonicalization), and `migrations/38_work_clustering_data_hygiene.sql` (Google clustering hygiene rebuild).
- Controlled data load: run the explicit migration tool directly:
  `node frontend/scripts/migrate-s3-to-db-v2.js --prefix books/v1/ --limit 1000`
- Verification and rollback guidance: follow `docs/troubleshooting.md` and `docs/edition_clustering.md` after each batch.

## Description Formatting Contract
- Book description transformation is backend-only.
- `/api/books/**` and `/api/books/search` expose canonical `descriptionContent.html` (sanitized) and `descriptionContent.text` (plain text).
- Frontend clients must render API-provided fields and must not run independent markdown/html transformation logic.
