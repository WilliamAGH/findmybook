# Configuration

## Environment Variables
Key variables in `.env`:

| Variable | Purpose |
| -------- | ------- |
| `SERVER_PORT` | App server port |
| `SPRING_DATASOURCE_*` | Database connection |
| `DATABASE_URL` / `POSTGRES_URL` / `JDBC_DATABASE_URL` | Fallback database URL inputs normalized into `spring.datasource.url` when `SPRING_DATASOURCE_URL` is not set |
| `OPENAI_API_KEY` | OpenAI-compatible API key for generation and embeddings |
| `OPENAI_BASE_URL` | OpenAI-compatible base URL for generation and embeddings |
| `OPENAI_MODEL` | Canonical inference model for AI book content and SEO metadata generation |
| `OPENAI_REASONING_EFFORT` | Optional canonical gateway reasoning effort; leave unset to use the model default. Invalid values fail startup and report the accepted tokens. OFF (`none`) is honored only for GENERAL-class gateway keys — other key classes are clamped to reasoning-ON |
| `OPENAI_EMBEDDINGS_MODEL` | Canonical embeddings model for vector calculations |

OpenAI-compatible requests use a gateway URL configured via `OPENAI_BASE_URL`
(see the checked-in `.env.example` placeholder) with `muse-glimmer-1.5` for generation in the
checked-in `.env.example` defaults. Every request also carries `X-Tier` for queue
routing and `X-User-ID` in the form `findmybook:<purpose>:<tier>` for gateway
workload cost attribution, where `<purpose>` is `bookContent`, `bookSeoMetadata`, or
`bookSimilarityEmbedding` and `<tier>` is `live` or `batch`; these headers are internal to the gateway and are not
forwarded to model providers. Live book-content requests also send `X-LGW-First-Byte-Budget-S`
in seconds. The budget is the shortest of the request timeout, read timeout, and time left on
the generation stream. The gateway applies its own minimum to that budget. Batch requests omit it.
| `AI_DEFAULT_MAX_PARALLEL` | Global outbound AI queue executor cap, coerced to `2..20`; background work may occupy at most `cap - 1` so one slot remains available for foreground generation |
| `APP_AI_QUEUE_BACKGROUND_MAX_PENDING` | Max pending background ingestion AI jobs (default `100`) |
| `APP_SEO_MAX_DESCRIPTION_LENGTH` | Fallback book meta description truncation length when no persisted SEO row exists (default `160`) |
| `APP_WEEKLY_REFRESH_ENABLED` | Enables the weekly orchestrator that runs NYT ingest + recommendation refresh |
| `APP_WEEKLY_REFRESH_CRON` | Weekly orchestrator cron expression (default `0 0 4 * * SUN`) |
| `APP_WEEKLY_REFRESH_NYT_PHASE_ENABLED` | Enables/disables the NYT phase inside the weekly orchestrator |
| `APP_WEEKLY_REFRESH_RECOMMENDATION_PHASE_ENABLED` | Enables/disables recommendation-cache refresh inside the weekly orchestrator |
| `APP_RECOMMENDATIONS_REFRESH_TTL_DAYS` | TTL days applied during full recommendation refresh (`book_recommendations.expires_at`) |
| `APP_SIMILARITY_EMBEDDINGS_ENABLED` | Enables lightweight scheduled refresh for missing/stale book similarity embeddings (default `true`) |
| `APP_SIMILARITY_EMBEDDINGS_INITIAL_DELAY_MS` | Initial delay before the embedding catch-up scheduler starts (default `30000`) |
| `APP_SIMILARITY_EMBEDDINGS_FIXED_DELAY_MS` | Delay between embedding catch-up scheduler passes (default `60000`) |
| `APP_SIMILARITY_EMBEDDINGS_REFRESH_BATCH_SIZE` | Number of candidate books inspected per scheduler pass (default `25`) |
| `APP_SIMILARITY_EMBEDDINGS_SCHEDULER_ENQUEUE_LIMIT` | Maximum embedding refresh tasks enqueued per scheduler pass (default `25`) |
| `APP_SIMILARITY_EMBEDDINGS_SCHEDULER_MAX_PENDING` | Central AI queue pending-depth ceiling that pauses scheduled embedding enqueue (default `100`) |
| `APP_SIMILARITY_EMBEDDINGS_MAX_SECTION_TEXT_CHARS` | Rendered section character ceiling before hashing; default `15000` bounds refresh work and participates in the vector model contract |
| `APP_SIMILARITY_EMBEDDINGS_INPUT_TOKEN_COMFORT_LIMIT` | Conservative per-item estimated token budget before client-side embeddings splitting (default `8192`, capped at `8192`, participates in the section-cache contract) |
| `APP_SIMILARITY_EMBEDDINGS_REQUEST_INPUT_BATCH_SIZE` | Maximum embeddings input array size per provider request; runtime may reduce this to preserve request-token headroom (default `32`) |
| `APP_NYT_SCHEDULER_STANDALONE_ENABLED` | Enables standalone NYT `@Scheduled` execution when not using the weekly orchestrator |
| `GOOGLE_BOOKS_API_KEY` | Book data source |
| `S3_*` | S3 storage configuration (credentials, bucket, CDN URLs) |
| `S3_ENABLED` | When `false`, S3 cover storage and CDN URL resolution are disabled; bare S3 keys do not count as usable covers for URL resolution, and supplied external fallback URLs are used. Backfill candidate selection is independent of this flag (see `docs/troubleshooting.md`). (default `true`) |
| `S3_WRITE_ENABLED` | Enables/disables S3 cover uploads at runtime (`false` skips upload attempts without disabling S3 cover URL resolution) |
| `APP_ADMIN_PASSWORD` | Admin user password |
| `APP_USER_PASSWORD` | Basic user password |
| `SPRING_MVC_PROBLEMDETAILS_ENABLED` | Enables RFC 9457 Problem Details responses for MVC exception flows (`true` by default in this repo) |

## Container Health and Rolling Deployments

The production image exposes Spring Boot's readiness and liveness probe groups on the main server port. Its Docker health check calls `GET /readyz`. Dokploy's application owner controls update and rollback policy; native Swarm `start-first` admission keeps the previous task serving until a fresh replacement passes that health check.

Deployment readiness intentionally uses Spring's `readinessState` group rather than `/actuator/health`. The aggregate endpoint includes page, search, database, and S3 diagnostics whose external failures are operational signals but must not make an otherwise ready replacement fail its rollout.

Keep the image-owned `HEALTHCHECK`; the probe reads `SERVER_PORT` so it follows the actual server port. For singleton reloads, placement must allow a temporary second task and both update and rollback must permit overlap. Admit the additional memory and database connections before changing the policy. Docker's stop grace must cover Spring's graceful-shutdown deadline. This provides HTTP deployment continuity, not host failover or durable in-flight WebSocket/SSE sessions; clients reconnect after a replacement.

Spring Boot exposes the Prometheus scrape endpoint at `GET /actuator/prometheus`. The
application includes a Prometheus registry, and web exposure is limited to the `health`
and `prometheus` actuator endpoints. The Prometheus endpoint requires the existing
`admin` HTTP Basic credentials; availability probes remain public.

OpenTelemetry tracing uses W3C `traceparent` propagation by default and populates
`trace_id` and `span_id` on log lines from SLF4J MDC. OTLP export for traces, metrics,
and logs stays disabled unless explicitly opted in; to export traces, set both
`MANAGEMENT_TRACING_EXPORT_OTLP_ENABLED=true` and
`MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=<collector-url>/v1/traces`.

## User Accounts

| Username | Role(s) | Access | Password Env Variable |
| -------- | ------- | ------ | -------------------- |
| `admin` | `ADMIN`, `USER` | All + `/admin/**` | `APP_ADMIN_PASSWORD` |
| `user` | `USER` | General features | `APP_USER_PASSWORD` |

## Database Connection
If you use a Postgres URI like `postgres://user:pass@host:port/db?sslmode=prefer`, convert it to JDBC format in `application.properties` or via environment variables:

```bash
export SPRING_DATASOURCE_URL="jdbc:postgresql://<host>:<port>/<db>?sslmode=prefer"
export SPRING_DATASOURCE_USERNAME="<user>"
export SPRING_DATASOURCE_PASSWORD="<pass>"
```

Startup now fails fast with a clear error when database-required profiles are active and no datasource URL is configured. Set one of `SPRING_DATASOURCE_URL`, `DATABASE_URL`, `POSTGRES_URL`, or `JDBC_DATABASE_URL`. For explicit database-less startup, set `SPRING_PROFILES_ACTIVE=nodb`.

The base Hikari pool validates idle JDBC connections every 60 seconds while retaining the 30-minute connection lifetime. PostgreSQL `tcpKeepAlive` is also enabled so the driver uses the operating system's TCP keepalive policy; no custom connection test query replaces driver validation.

`HikariJdbcRecoveryTest` exercises terminated idle backends and unavailable
replacement connections against isolated PostgreSQL using this pool configuration.
Book reads fail within the configured acquisition budget while replacements are
unavailable; the outbox relay records the cause and backs off. After connectivity
returns, Hikari's connection-creation backoff can delay recovery, so a failed
immediate retry does not by itself mean the pool is stuck. Transport failures must
be correlated with database and host-network evidence before changing pool timing.

Book card, list, and detail SQL projections are owned by
`src/main/resources/optimized_book_queries.sql`. Apply compatible changes with
`make db-apply-display-queries`, using an injected application datasource environment
or a trusted `PSQL` command override. It does not read a local `.env` file.
The target replaces only these three functions and their shared provider-metadata selector
in one transaction, preserving their signatures, grants, and stored book data;
it does not replay unrelated schema or edition-function changes. A Git push or
application restart does not apply SQL functions. Each distinct requested book
must produce one result, even when it has several records from the same provider.

## Frontend Static Asset Caching

- The Spring resource handler serves `/frontend/**` with `Cache-Control: no-cache, must-revalidate`.
- This prevents stale SPA bundles when entry filenames remain stable (`app.js`, `app.css`).
- Browser validation happens on each request while still allowing conditional responses (`Last-Modified`/`ETag` semantics).

## Outbound HTTP Clients

- Spring Boot owns prototype `WebClient.Builder` instances so per-service base URLs and request settings cannot leak across clients.
- Shared connector policy follows redirects and limits both connection establishment and stalled response reads to 5 seconds through `spring.http.clients`.
- Services may apply shorter request deadlines when their user-facing latency budget requires faster failure.
- WebClient buffering follows `spring.http.codecs.max-in-memory-size` (10 MB); narrower consumers such as the OpenGraph cover loader enforce their own smaller streaming limit.

## SPA Shell Delivery

- Public HTML routes are served through server-generated SPA shells only (`/`, `/search`, `/explore`, `/categories`, `/book/{identifier}`, `/sitemap`, `/sitemap/{view}/{letter}/{page}`, `/404`, `/error`).
- Route SEO metadata is resolved server-side and is also available via `GET /api/pages/meta?path=...` for SPA navigation updates.
- Book detail `og:image` metadata points to the dynamic PNG endpoint `GET /api/pages/og/book/{identifier}`.
- Route matching/canonicalization rules are delivered by the backend route manifest, embedded as `window.__FMB_ROUTE_MANIFEST__` and available at `GET /api/pages/routes`.
- Trailing-slash page requests are permanently redirected (`308`) to canonical non-slash routes before security filtering; query strings are preserved.
- The sitemap landing route emits an origin-relative canonical `Location` with no scheme or host, so forwarded origin metadata cannot influence its redirect target.
- `/frontend/index.html` is intentionally not part of runtime static assets. If generated during frontend build, Gradle fails packaging to prevent fallback HTML reintroduction.

## SEO Image Cache

- Dynamic book OpenGraph PNG payloads use the `bookOgImages` Spring cache region.
- The primary manager (`CacheComponentsConfig`) bounds retained encoded PNG payloads using `app.cache.book-og-images.maximum-weight` (default `256MB`, or 256 MiB), with six-hour access expiry and asynchronous loading. Both resolved-book and missing-book images share this budget; oversized images are served without retention. Eviction is asynchronous and can temporarily exceed the payload budget; this is not a hard cap on total JVM heap or concurrent rendering allocations.
- `spring.cache.caffeine.spec` does not configure this custom cache; other cache regions retain their existing policies.
- Image responses are emitted with `Cache-Control: public, max-age=86400, s-maxage=86400, stale-while-revalidate=3600`.

## AI Queue Priorities

- Foreground Svelte-triggered AI requests are always dequeued before ingestion/background requests.
- Background ingestion jobs are bounded by `APP_AI_QUEUE_BACKGROUND_MAX_PENDING` and are dropped with explicit warnings when the cap is reached.
- Foreground page-load AI requests are not blocked by the background pending cap.

## Book Similarity Embedding Refresh

- Book similarity embeddings use the central AI queue for outbound embedding calls; foreground AI tasks keep priority over scheduled embedding refresh.
- Missing/stale work is derived from Postgres source hashes and timestamps, so container restarts do not lose outstanding embedding work.
- On-demand similar-book requests enqueue the source book for refresh, while the scheduler continuously backfills bounded missing/stale batches.
- The scheduler pauses when central AI queue pending depth reaches `APP_SIMILARITY_EMBEDDINGS_SCHEDULER_MAX_PENDING`, preventing large backlogs from filling memory faster than work drains.
- Similar-book reads prefer the active source/input-contract vector rows; while a contract backfill is incomplete, they may serve the previous same-profile section-fusion vector contract before using recommendation rows.
- The embedding client keeps OpenAI-compatible array batching, but pre-splits each request item to the `APP_SIMILARITY_EMBEDDINGS_INPUT_TOKEN_COMFORT_LIMIT` budget using a conservative UTF-8 byte estimate capped at 8192. Oversized sections are embedded as bounded chunks and fused back into one section vector before persistence, so one long description cannot overflow qwen3-embedding-4b's 32k per-item context window.

## Weekly Catalog Refresh

- Weekly orchestration is driven by `app.weekly-refresh.*`.
- Default behavior runs both phases in one cron cycle:
  - NYT ingest (`NewYorkTimesBestsellerScheduler.forceProcessNewYorkTimesBestsellers()`).
  - Recommendation expiry refresh (`RecommendationCacheRefreshUseCase.refreshAllRecommendations()`).
- `app.nyt.scheduler.standalone-enabled` defaults to `false` so NYT ingest is not scheduled twice when weekly orchestration is enabled.
- The NYT phase reports success only after at least one usable list produces at least one
  persisted bestseller membership. Empty or unusable provider responses fail the phase.
