# External API Logging Guide

## Scope

This guide covers records emitted by active `ExternalApiLogger` call sites. Every record emitted by `ExternalApiLogger` begins with `external_api event=`.

Provider ordering is owned by each calling search flow, so this guide does not prescribe a universal provider sequence. Credential query parameters recognized by the canonical `ExternalApiLogger` sanitizer are masked in complete rendered log events, including failure causes and framework checkpoints.

The sink masks `api-key`, `api_key`, `token`, `access_token`, `client_secret`, and
signed-URL credential fields (`Signature`, `X-Amz-Signature`, `X-Amz-Credential`,
`X-Amz-Security-Token`, their `X-Goog` equivalents, `AWSAccessKeyId`, and
`GoogleAccessId`). A bare `key=` is masked only when it is a URL query parameter
introduced by `?` or `&`; domain diagnostics such as
`bucket=covers key=images/books/cover.jpg` remain available for correlation.

## Active Record Formats

Runtime-specific values are shown with angle brackets.

### Google Books Search Pages

```text
external_api event=attempt api=GoogleBooks operation=SEARCH_PAGE auth=authenticated query='<query> start=<offset>'
external_api event=attempt api=GoogleBooks operation=SEARCH_PAGE auth=unauthenticated query='<query> start=<offset>'
external_api event=success api=GoogleBooks operation=SEARCH_PAGE result_count=<count> query='<query> start=<offset>'
external_api event=failure api=GoogleBooks operation=SEARCH_PAGE query='<query> start=<offset>' reason='<reason>'
```

A zero result count is emitted as `event=success`.

### Open Library Searches

Open Library emits `SEARCH_TITLE`, `SEARCH_AUTHOR`, or `SEARCH_EVERYTHING`.

```text
external_api event=attempt api=OpenLibrary operation=<operation> auth=unauthenticated query='<query>'
external_api event=success api=OpenLibrary operation=<operation> result_count=<count> query='<query> start=<offset> limit=<limit>'
```

### Google Books HTTP Records

Google search pages emit request and response records. Google volume fetches emit the response record on success.

```text
external_api event=http_request auth=authenticated method=GET url=<url>
external_api event=http_request auth=unauthenticated method=GET url=<url>
external_api event=http_response status=<status> url=<url> body_bytes=<bytes>
```

### Google Books Volume Failures

```text
external_api event=failure api=GoogleBooks operation=FETCH_VOLUME query='<url>' reason='<reason>'
```

### Circuit Breaker Events

Authenticated Google calls emit:

```text
external_api event=circuit_breaker_open api=GoogleBooks auth=authenticated query='<query-or-book-id>'
```

### Persistence Hydration

When externally sourced books are persisted, the batch persistence service emits:

```text
external_api event=hydration_start context=<context> identifier='<book-id>' correlation='<context>'
external_api event=hydration_success context=<context> identifier='<book-id>' canonical_id='<book-id>' tier='POSTGRES_UPSERT'
```

## Tags Not Emitted by Current Call Sites

Do not rely on `event=tiered_search_start`, `event=tiered_search_complete`, or `event=fallback_disabled` records. Current production call sites do not emit them.

## Filtering Logs

### All External API Records

```bash
grep "external_api event=" application.log
tail -f application.log | grep "external_api event="
```

### Failures

```bash
grep "external_api event=failure" application.log
```

### Google Search Pages

```bash
grep "external_api .*operation=SEARCH_PAGE" application.log
```

### Open Library Searches

```bash
grep "external_api .*api=OpenLibrary" application.log
```

### Circuit Breaker Events

```bash
grep "external_api event=circuit_breaker_open" application.log
```

### Hydration Events

```bash
grep "external_api event=hydration_" application.log
```

## Troubleshooting

### No external results

Verify `app.features.external-fallback.enabled` in `application.yml`. Disabling the fallback does not currently emit an `event=fallback_disabled` record.

### Authenticated Google calls are blocked

Look for:

```text
external_api event=circuit_breaker_open api=GoogleBooks
```

Then inspect nearby `event=failure` records for the triggering reason.

### Open Library author searches

Look for an Open Library `operation=SEARCH_AUTHOR` attempt.

## Active Integration Points

1. **ExternalApiLogger.java** — canonical formatter and sensitive-parameter masking.
2. **GoogleApiFetcher.java** — Google search-page, volume-failure, HTTP, and circuit-breaker records.
3. **OpenLibraryBookDataService.java** — Open Library search attempt and success records.
4. **NewYorkTimesService.java** — credential-safe NYT overview attempt and failure records; causes remain available for diagnostics while rendered sinks redact credentials.
5. **BookExternalBatchPersistenceService.java** — hydration start and success records (direct `logger.error`/`warn` lines in that service still use the legacy `[EXTERNAL-API]` prefix).
