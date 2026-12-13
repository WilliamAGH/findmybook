# FindMyBook Agent Rules

> Extends global rules in ~/.claude/CLAUDE.md (0-series families); this file holds only repository-specific rules and architecture.

## Prerequisite Reading
- Before editing `src/main/java/**` or `src/test/java/**`, read `docs/development.md`.
- Before editing `src/main/resources/templates/**` or `src/main/resources/static/**`, read `docs/features.md` and `docs/api.md`.
- Before editing SQL or schema files, read `docs/database_id_strategy.md` and `docs/configuration.md`.
- Before changing runtime flags or startup behavior, read `docs/troubleshooting.md` and `docs/configuration.md`.

## Technology & Runtime Defaults [ENV1]
- [ENV1a] Backend baseline is Spring Boot 4.0.x on Java 25.
- [ENV1b] Default local port is `8095` unless explicitly overridden.
- [ENV1c] Production URL is `https://findmybook.net`.
- [ENV1d] Primary data store is PostgreSQL; the canonical schema lives in `src/main/resources/schema.sql`.
- [ENV1e] Integration branch is `dev`. Git hooks use lefthook (`brew install lefthook`, then `make hooks`): pre-commit runs hygiene checks and pre-push runs build/test gates.

## Backend Architecture [ARC1] & [BE1]
- [ARC1b] Put net-new backend work under the canonical package roots: `net.findmybook.boot`, `net.findmybook.application`, `net.findmybook.domain`, `net.findmybook.adapters`, `net.findmybook.support`.
- [ARC1d] Migrate incrementally: legacy packages remain operable while new seams move into canonical roots.
- [BE1a] Backend flow stays `Controller -> Service/Use Case -> Repository/Adapter`. Controllers translate HTTP and application contracts and delegate to one service or use case.
- [BE1b] Services and use cases own business logic, orchestration, and transaction boundaries.
- [BE1c] Repositories and adapters perform data access only, without business policy.
- [BE1d] Do not import controllers into services or services into repositories.
- [BE1e] Use constructor injection only; do not use field injection.
- [BE1f] Annotate read-only service operations with `@Transactional(readOnly = true)` when transaction scopes apply.
- [TYP0d] Use `Optional<T>` for nullable returns only; do not accept `Optional` parameters.
- [NAM1] Do not use `I`-prefix interface names or `*Impl` class suffixes, and use `UPPER_SNAKE_CASE` in constants files.
- [DOC1a] Add Javadocs on public classes, interfaces, enums, and public methods explaining why the code exists and what contract it fulfills.

## Database & API [DB1] & [API1]
- [DB1a] Use manual SQL migrations and SQL scripts only; do not introduce Flyway, Liquibase, or automatic schema migration on boot.
- [DB1c] Keep SQL typed and parameterized; never interpolate user input into SQL strings.
- [DB1d] Preserve compatibility with `src/main/resources/schema.sql`.
- [DB1e] Temporary `.sql` planning files may exist, but agents do not execute ad-hoc schema changes directly.
- [API1a] Preserve stable endpoint behavior unless a breaking change is requested.
- [API1c] Update `docs/api.md` in the same change when endpoint behavior, parameters, or response shapes change.

## Frontend [FE1]–[FE3]
- [FE1a] Treat `src/main/resources/templates/` Thymeleaf views as maintenance-only for bug fixes and parity work.
- [FE1b] Build net-new frontend features in the Svelte 5 + Vite app under `frontend/`.
- [FE1c] Keep existing Thymeleaf routes functional while migrating feature-by-feature.
- [FE1d] Keep frontend build assets deterministic and checked in only when repository policy requires them.
- [FE1e] Do not introduce SvelteKit SSR unless explicitly requested.
- [FE2a] Frontend reads and writes data through backend HTTP endpoints only, never direct database access.
- [FE2b] Validate boundary payloads with typed Zod schemas (`safeParse()`) in frontend code.
- [FE2c] Keep authentication and security enforcement on the backend; do not duplicate trust logic in the frontend.
- [FE3a] Use local component state or focused module state; avoid unbounded global state.
- [FE3b] Use Vitest and Testing Library for Svelte unit and component tests.
- [FE3c] Use Tailwind utility classes for styling; avoid inline styles and `!important`.
- [FE3d] Keep API clients, state modules, and components separated by responsibility.

## Testing & Verification [TST1] & [VER1]
- [TST1b] Write unit tests in Arrange-Act-Assert structure using `should_ExpectedBehavior_When_StateUnderTest` naming.
- [TST1c] Mirror source packages under `src/test/java/net/findmybook/...`.
- [TST1d] Store fixtures under `src/test/resources/fixtures/` and mock responses under `src/test/resources/mock-responses/`.
- [VER1a] Backend compile/test: `make test` or `./gradlew test` (targeted runs via `./gradlew test --tests ClassName` or `make test TEST_ARGS='--tests ClassName'`).
- [VER1b] Local runtime verification: `SPRING_PROFILES_ACTIVE=dev SERVER_PORT=8095 ./gradlew bootRun`.
- [VER1c] Frontend checks: `pnpm --dir frontend run build:css`, plus `dev`, `test`, `check`, `build`, and `validate` scripts under `frontend/`.
- [VER1e] Verify both desktop and mobile rendering paths for UI changes.
