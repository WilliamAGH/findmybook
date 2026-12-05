package net.findmybook.service;

import net.findmybook.dto.BookAggregate;
import net.findmybook.support.retry.AdvisoryLockAcquisitionException;
import net.findmybook.util.IdGenerator;
import net.findmybook.util.IsbnUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single source of truth for all book-aggregate writes.
 *
 * <p>Owns inserts and upserts to: {@code books}, {@code authors},
 * {@code book_authors_join}, {@code book_external_ids},
 * {@code book_image_links}, {@code book_dimensions}, and
 * {@code events_outbox}.  All writes execute in a single transaction
 * with UPSERT semantics and freshness guards so stale data never
 * overwrites newer records.
 */
@Service
public class BookUpsertService {
    private static final Logger log = LoggerFactory.getLogger(BookUpsertService.class);

    private static final long FNV_64_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_64_PRIME = 0x100000001b3L;

    private final JdbcTemplate jdbcTemplate;
    private final BookUpsertTransactionService bookUpsertTransactionService;
    private final BookImageLinkPersistenceService bookImageLinkPersistenceService;
    private final BookOutboxEventService bookOutboxEventService;

    public BookUpsertService(
        JdbcTemplate jdbcTemplate,
        BookUpsertTransactionService bookUpsertTransactionService,
        BookImageLinkPersistenceService bookImageLinkPersistenceService,
        BookOutboxEventService bookOutboxEventService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.bookUpsertTransactionService = bookUpsertTransactionService;
        this.bookImageLinkPersistenceService = bookImageLinkPersistenceService;
        this.bookOutboxEventService = bookOutboxEventService;
    }

    /**
     * Writes the aggregate into canonical tables, emitting an outbox event in the same transaction.
     */
    @Transactional
    public UpsertResult upsert(BookAggregate aggregate) {
        if (aggregate == null) {
            throw new IllegalArgumentException("BookAggregate cannot be null");
        }
        if (aggregate.title() == null || aggregate.title().isBlank()) {
            throw new IllegalArgumentException("Book title is required");
        }

        log.debug("Upserting book: title='{}', isbn13='{}', source='{}'",
            aggregate.title(),
            aggregate.isbn13(),
            aggregate.identifiers() != null ? aggregate.identifiers().source() : "UNKNOWN"
        );
        Optional<UUID> existingBookId = findExistingBookId(aggregate);
        boolean isNew = existingBookId.isEmpty();
        UUID bookId = existingBookId.orElseGet(() -> UUID.fromString(IdGenerator.uuidV7()));

        if (isNew) {
            log.info("Creating new book: id={}, title='{}'", bookId, aggregate.title());
        } else {
            log.info("Updating existing book: id={}, title='{}'", bookId, aggregate.title());
        }
        String slug = upsertBookRecord(bookId, aggregate, isNew);
        if (aggregate.authors() != null && !aggregate.authors().isEmpty()) {
            bookUpsertTransactionService.upsertAuthors(bookId, aggregate.authors());
        }
        if (aggregate.identifiers() != null) {
            bookUpsertTransactionService.upsertExternalIds(bookId, aggregate.identifiers());
        }
        BookImageLinkPersistenceService.ImageLinkPersistenceResult imageLinkPersistenceResult =
            bookImageLinkPersistenceService.persistImageLinks(bookId, aggregate.identifiers());
        if (aggregate.categories() != null && !aggregate.categories().isEmpty()) {
            bookUpsertTransactionService.upsertCategories(bookId, aggregate.categories());
        }
        if (aggregate.dimensions() != null) {
            bookUpsertTransactionService.upsertDimensions(bookId, aggregate.dimensions());
        }

        Map<String, String> normalizedImageLinks = imageLinkPersistenceResult.normalizedImageLinks();
        String source = aggregate.identifiers() != null ? aggregate.identifiers().source() : null;
        String context = source != null ? source : "POSTGRES_UPSERT";
        String canonicalImageUrl = imageLinkPersistenceResult.canonicalImageUrl();

        if (isNew) {
            bookUpsertTransactionService.clusterNewBook(bookId, aggregate);
        }
        bookOutboxEventService.emitBookUpsert(new BookOutboxEventService.BookUpsertRequest(
            bookId,
            slug,
            aggregate.title(),
            isNew,
            context,
            canonicalImageUrl,
            normalizedImageLinks,
            source
        ));
        log.info("Successfully upserted book: id={}, slug='{}', isNew={}", bookId, slug, isNew);
        return UpsertResult.builder()
            .bookId(bookId)
            .slug(slug)
            .isNew(isNew)
            .build();
    }

    private Optional<UUID> findExistingBookId(BookAggregate aggregate) {
        List<Long> lockKeys = computeBookLockKeys(aggregate);
        if (lockKeys.isEmpty()) {
            log.warn("Book has no identifiers (ISBN/externalId) - cannot use advisory lock. Race condition possible.");
            return lookupByIdentifiers(aggregate);
        }
        for (Long lockKey : lockKeys) {
            try {
                jdbcTemplate.query("SELECT pg_advisory_xact_lock(?)", rs -> null, lockKey);
                log.debug("Acquired advisory lock {} for book lookup", lockKey);
            } catch (DataAccessException e) {
                log.error("Failed to acquire advisory lock {} during book lookup: {}", lockKey, e.getMessage(), e);
                throw new AdvisoryLockAcquisitionException(lockKey, e);
            }
        }
        return lookupByIdentifiers(aggregate);
    }

    private String upsertBookRecord(UUID bookId, BookAggregate aggregate, boolean isNew) {
        String slug = bookUpsertTransactionService.resolvePersistedSlug(aggregate.title(), bookId, isNew);
        bookUpsertTransactionService.upsertBookRecord(bookId, aggregate, slug);
        return slug;
    }

    private Optional<UUID> lookupByIdentifiers(BookAggregate aggregate) {
        if (aggregate.identifiers() != null) {
            String source = aggregate.identifiers().source();
            String externalId = aggregate.identifiers().externalId();

            if (source != null && externalId != null) {
                Optional<UUID> existing = findBookByExternalId(source, externalId);
                if (existing.isPresent()) {
                    log.debug("Found existing book {} by external identifier {}/{}", existing.get(), source, externalId);
                    return existing;
                }
            }
        }

        String sanitizedIsbn13 = IsbnUtils.sanitize(aggregate.isbn13());
        if (sanitizedIsbn13 != null) {
            Optional<UUID> existing = findBookByIsbn13(sanitizedIsbn13);
            if (existing.isPresent()) {
                log.debug("Found existing book {} by ISBN-13 {}", existing.get(), sanitizedIsbn13);
                return existing;
            }
        }

        String sanitizedIsbn10 = IsbnUtils.sanitize(aggregate.isbn10());
        if (sanitizedIsbn10 != null) {
            Optional<UUID> existing = findBookByIsbn10(sanitizedIsbn10);
            if (existing.isPresent()) {
                log.debug("Found existing book {} by ISBN-10 {}", existing.get(), sanitizedIsbn10);
                return existing;
            }
        }

        Optional<UUID> clusteredMatch = findBookByWorkCluster(isbn13IdentityForLookup(aggregate));
        if (clusteredMatch.isPresent()) {
            log.debug("Found existing book {} via work cluster lookup", clusteredMatch.get());
            return clusteredMatch;
        }

        return Optional.empty();
    }

    private Optional<UUID> findBookByExternalId(String source, String externalId) {
        UUID id = jdbcTemplate.query(
            "SELECT book_id FROM book_external_ids WHERE source = ? AND external_id = ? LIMIT 1",
            rs -> rs.next() ? (UUID) rs.getObject("book_id") : null,
            source, externalId
        );
        return Optional.ofNullable(id);
    }

    private Optional<UUID> findBookByIsbn13(String isbn13) {
        String sanitized = IsbnUtils.sanitize(isbn13);
        if (sanitized == null) {
            return Optional.empty();
        }

        Optional<UUID> exact = queryBookByIsbn13(sanitized);
        if (exact.isPresent()) {
            return exact;
        }

        return queryBookByIsbn10(IsbnUtils.toIsbn10(sanitized));
    }

    private Optional<UUID> queryBookByIsbn13(String isbn13) {
        if (isbn13 == null || isbn13.isBlank()) {
            return Optional.empty();
        }
        UUID id = jdbcTemplate.query(
            "SELECT id FROM books WHERE isbn13 = ? LIMIT 1",
            rs -> rs.next() ? (UUID) rs.getObject("id") : null,
            isbn13
        );
        return Optional.ofNullable(id);
    }

    private Optional<UUID> findBookByIsbn10(String isbn10) {
        String sanitized = IsbnUtils.sanitize(isbn10);
        if (sanitized == null) {
            return Optional.empty();
        }

        Optional<UUID> exact = queryBookByIsbn10(sanitized);
        if (exact.isPresent()) {
            return exact;
        }

        return queryBookByIsbn13(IsbnUtils.toIsbn13(sanitized));
    }

    private Optional<UUID> queryBookByIsbn10(String isbn10) {
        if (isbn10 == null || isbn10.isBlank()) {
            return Optional.empty();
        }
        UUID id = jdbcTemplate.query(
            "SELECT id FROM books WHERE isbn10 = ? LIMIT 1",
            rs -> rs.next() ? (UUID) rs.getObject("id") : null,
            isbn10
        );
        return Optional.ofNullable(id);
    }

    private Optional<UUID> findBookByWorkCluster(String sanitizedIsbn13) {
        if (sanitizedIsbn13 == null) {
            return Optional.empty();
        }

        String isbnPrefix = extractIsbnPrefix(sanitizedIsbn13);
        if (isbnPrefix == null) {
            return Optional.empty();
        }

        UUID id = jdbcTemplate.query(
            """
            SELECT wcm.book_id
            FROM work_clusters wc
            JOIN work_cluster_members wcm ON wcm.cluster_id = wc.id
            WHERE wc.isbn_prefix = ?
              AND wcm.is_primary = true
            LIMIT 1
            """,
            rs -> rs.next() ? (UUID) rs.getObject("book_id") : null,
            isbnPrefix
        );
        return Optional.ofNullable(id);
    }

    private List<Long> computeBookLockKeys(BookAggregate aggregate) {
        TreeSet<Long> orderedLockKeys = new TreeSet<>();
        if (aggregate.identifiers() != null) {
            String source = aggregate.identifiers().source();
            String externalId = aggregate.identifiers().externalId();
            if (source != null && externalId != null && !externalId.isBlank()) {
                orderedLockKeys.add(fnv1a64("EXTERNAL:" + source + ":" + externalId.trim()));
            }
        }

        String isbn13Identity = isbn13IdentityForLookup(aggregate);
        if (isbn13Identity != null) {
            orderedLockKeys.add(fnv1a64("ISBN:" + isbn13Identity));
        }

        return new ArrayList<>(orderedLockKeys);
    }

    private String isbn13IdentityForLookup(BookAggregate aggregate) {
        String isbn13Identity = IsbnUtils.isbn13Identity(aggregate.isbn13());
        if (isbn13Identity != null) {
            return isbn13Identity;
        }
        return IsbnUtils.isbn13Identity(aggregate.isbn10());
    }

    private static long fnv1a64(String input) {
        long hash = FNV_64_OFFSET_BASIS;
        for (int i = 0; i < input.length(); i++) {
            hash ^= input.charAt(i);
            hash *= FNV_64_PRIME;
        }
        return hash & Long.MAX_VALUE;
    }

    private String extractIsbnPrefix(String isbn13) {
        if (isbn13 == null || isbn13.isBlank()) {
            return null;
        }

        String digits = isbn13.chars()
            .filter(Character::isDigit)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();

        if (digits.length() != IsbnUtils.ISBN_13_LENGTH) {
            return null;
        }

        return digits.substring(0, 11);
    }

    public record UpsertResult(
        UUID bookId,
        String slug,
        boolean isNew
    ) {

        /** Starts a builder with every component unset. */
        public static Builder builder() {
            return new Builder();
        }

        /** Fluent builder that assembles one {@link UpsertResult}. */
        public static final class Builder {
            private UUID bookId;
            private String slug;
            private boolean isNew;

            private Builder() {
            }

            public Builder bookId(UUID bookId) {
                this.bookId = bookId;
                return this;
            }

            public Builder slug(String slug) {
                this.slug = slug;
                return this;
            }

            public Builder isNew(boolean isNew) {
                this.isNew = isNew;
                return this;
            }

            public UpsertResult build() {
                return new UpsertResult(bookId, slug, isNew);
            }
        }
    }
}
