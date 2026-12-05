package net.findmybook.service;

import tools.jackson.databind.JsonNode;
import net.findmybook.util.ApplicationConstants;
import net.findmybook.util.CategoryNormalizer;
import net.findmybook.util.IdGenerator;
import net.findmybook.util.JdbcUtils;
import net.findmybook.util.LoggingUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Optional;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class BookCollectionPersistenceService {
    private static final Logger log = LoggerFactory.getLogger(BookCollectionPersistenceService.class);

    private final JdbcTemplate jdbcTemplate;

    public BookCollectionPersistenceService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Upserts a category into the book_collections table.
     *
     * <p>Uses {@link CategoryNormalizer#normalizeForDatabase(String)} to generate
     * a consistent normalized_name for database uniqueness constraints.
     *
     * @param displayName Human-readable category name
     * @return Optional containing the category ID, or empty if operation failed
     * @see CategoryNormalizer#normalizeForDatabase(String)
     */
    public Optional<String> upsertCategory(String displayName) {
        if (jdbcTemplate == null || displayName == null || displayName.isBlank()) {
            return Optional.empty();
        }

        // Use CategoryNormalizer for consistent normalization (DRY principle)
        String normalized = CategoryNormalizer.normalizeForDatabase(displayName);

        try {
            String id = jdbcTemplate.queryForObject(
                "INSERT INTO book_collections (id, collection_type, source, display_name, normalized_name, created_at, updated_at) " +
                "VALUES (?, 'CATEGORY', ?, ?, ?, NOW(), NOW()) " +
                "ON CONFLICT (collection_type, source, normalized_name) WHERE collection_type = 'CATEGORY' AND normalized_name IS NOT NULL " +
                "DO UPDATE SET display_name = EXCLUDED.display_name, updated_at = NOW() RETURNING id",
                (rs, rowNum) -> rs.getString("id"),
                IdGenerator.generateShort(),
                ApplicationConstants.Provider.GOOGLE_BOOKS,
                displayName,
                normalized
            );
            return Optional.ofNullable(id);
        } catch (DataAccessException ex) {
            return JdbcUtils.optionalString(
                jdbcTemplate,
                "SELECT id FROM book_collections WHERE collection_type = 'CATEGORY' AND source = ? AND normalized_name = ?",
                ApplicationConstants.Provider.GOOGLE_BOOKS,
                normalized
            );
        }
    }

    public void addBookToCategory(String collectionId, String bookId) {
        if (jdbcTemplate == null || collectionId == null || bookId == null) {
            return;
        }
        JdbcUtils.executeUpdate(
            jdbcTemplate,
            "INSERT INTO book_collections_join (id, collection_id, book_id, created_at, updated_at) VALUES (?, ?, ?, NOW(), NOW()) " +
            "ON CONFLICT (collection_id, book_id) DO UPDATE SET updated_at = NOW()",
            IdGenerator.generateLong(),
            collectionId,
            UUID.fromString(bookId)
        );
    }

    public Optional<String> upsertBestsellerCollection(BestsellerCollectionDto dto) {
        if (jdbcTemplate == null || dto.listCode() == null || dto.publishedDate() == null) {
            return Optional.empty();
        }

        String normalized = dto.normalizedName() != null && !dto.normalizedName().isBlank()
            ? dto.normalizedName()
            : dto.listCode().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");

        String safeDisplayName = (dto.displayName() == null || dto.displayName().isBlank()) ? dto.listCode() : dto.displayName();
        String rawJson = dto.rawListJson() != null ? dto.rawListJson().toString() : null;

        try {
            String id = jdbcTemplate.queryForObject(
                "INSERT INTO book_collections (id, collection_type, source, provider_list_id, provider_list_code, display_name, normalized_name, description, bestsellers_date, published_date, updated_frequency, raw_data_json, created_at, updated_at) " +
                "VALUES (?, 'BESTSELLER_LIST', 'NYT', ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, NOW(), NOW()) " +
                "ON CONFLICT (source, provider_list_code, published_date) " +
                "DO UPDATE SET display_name = EXCLUDED.display_name, description = EXCLUDED.description, updated_frequency = COALESCE(EXCLUDED.updated_frequency, book_collections.updated_frequency), raw_data_json = EXCLUDED.raw_data_json, updated_at = NOW() RETURNING id",
                (rs, rowNum) -> rs.getString("id"),
                IdGenerator.generateShort(),
                dto.providerListId(),
                dto.listCode(),
                safeDisplayName,
                normalized,
                dto.description(),
                dto.bestsellersDate(),
                dto.publishedDate(),
                dto.updatedFrequency(),
                rawJson
            );

            return Optional.ofNullable(id);
        } catch (DataAccessException ex) {
            LoggingUtils.error(log, ex, "Failed upserting bestseller collection listCode={} publishedDate={}", dto.listCode(), dto.publishedDate());
            throw new IllegalStateException(
                "Failed upserting NYT bestseller collection listCode=%s publishedDate=%s"
                    .formatted(dto.listCode(), dto.publishedDate()),
                ex
            );
        }
    }

    public void upsertBestsellerMembership(BestsellerMembershipDto dto) {
        if (jdbcTemplate == null) {
            throw new IllegalStateException("JdbcTemplate unavailable for NYT bestseller membership persistence");
        }
        if (dto.collectionId() == null || dto.bookId() == null) {
            throw new IllegalArgumentException(
                "NYT bestseller membership requires collectionId and bookId; collectionId=%s bookId=%s"
                    .formatted(dto.collectionId(), dto.bookId())
            );
        }

        try {
            // Validate that bookId is a valid UUID
            UUID bookUuid = UUID.fromString(dto.bookId());

            if (dto.position() != null) {
                // Maintain the unique rank invariant by vacating any prior occupant
                // before assigning this rank to the incoming book.
                JdbcUtils.executeUpdate(
                    jdbcTemplate,
                    "UPDATE book_collections_join " +
                    "SET position = NULL, updated_at = NOW() " +
                    "WHERE collection_id = ? AND position = ? AND book_id <> ?",
                    dto.collectionId(),
                    dto.position(),
                    bookUuid
                );
            }

            log.debug("Inserting book into collection: collectionId='{}', bookId='{}', position={}, isbn13='{}'",
                dto.collectionId(), dto.bookId(), dto.position(), dto.providerIsbn13());

            JdbcUtils.executeUpdate(
                jdbcTemplate,
                "INSERT INTO book_collections_join (id, collection_id, book_id, position, weeks_on_list, rank_last_week, peak_position, provider_isbn13, provider_isbn10, provider_book_ref, raw_item_json, created_at, updated_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, NOW(), NOW()) " +
                "ON CONFLICT (collection_id, book_id) DO UPDATE SET position = EXCLUDED.position, weeks_on_list = COALESCE(EXCLUDED.weeks_on_list, book_collections_join.weeks_on_list), rank_last_week = COALESCE(EXCLUDED.rank_last_week, book_collections_join.rank_last_week), peak_position = COALESCE(EXCLUDED.peak_position, book_collections_join.peak_position), provider_isbn13 = COALESCE(EXCLUDED.provider_isbn13, book_collections_join.provider_isbn13), provider_isbn10 = COALESCE(EXCLUDED.provider_isbn10, book_collections_join.provider_isbn10), provider_book_ref = COALESCE(EXCLUDED.provider_book_ref, book_collections_join.provider_book_ref), raw_item_json = EXCLUDED.raw_item_json, updated_at = NOW()",
                IdGenerator.generateLong(),
                dto.collectionId(),
                bookUuid,
                dto.position(),
                dto.weeksOnList(),
                dto.rankLastWeek(),
                dto.peakPosition(),
                dto.providerIsbn13(),
                dto.providerIsbn10(),
                dto.providerBookRef(),
                dto.rawItemJson()
            );

            log.info("Successfully added book to collection: collectionId='{}', bookId='{}', position={}",
                dto.collectionId(), dto.bookId(), dto.position());
        } catch (IllegalArgumentException ex) {
            LoggingUtils.error(log, ex, "Invalid UUID format for bookId: {}", dto.bookId());
            throw ex;
        } catch (DataAccessException ex) {
            LoggingUtils.error(log, ex, "Database error adding book to collection: collectionId='{}', bookId='{}', position={}, isbn13='{}'",
                dto.collectionId(), dto.bookId(), dto.position(), dto.providerIsbn13());
            throw new IllegalStateException(
                "Failed persisting NYT bestseller membership collectionId=%s bookId=%s position=%s"
                    .formatted(dto.collectionId(), dto.bookId(), dto.position()),
                ex
            );
        }
    }

    public record BestsellerCollectionDto(String providerListId, String listCode, String displayName, String normalizedName, String description, LocalDate bestsellersDate, LocalDate publishedDate, String updatedFrequency, JsonNode rawListJson) {}

    public record BestsellerMembershipDto(String collectionId, String bookId, Integer position, Integer weeksOnList, Integer rankLastWeek, Integer peakPosition, String providerIsbn13, String providerIsbn10, String providerBookRef, String rawItemJson) {}

    public Optional<String> upsertList(String source,
                                       String providerListCode,
                                       LocalDate publishedDate,
                                       String displayName,
                                       LocalDate bestsellersDate,
                                       String updatedFrequency,
                                       String providerListId,
                                       JsonNode rawListJson) {
        if (jdbcTemplate == null || source == null || providerListCode == null || publishedDate == null) {
            return Optional.empty();
        }

        String deterministicKey = source + ":" + providerListCode + ":" + publishedDate.toString();
        String listId = UUID.nameUUIDFromBytes(deterministicKey.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();

        JdbcUtils.executeUpdate(
            jdbcTemplate,
            "INSERT INTO book_collections (id, collection_type, source, provider_list_id, provider_list_code, display_name, bestsellers_date, published_date, updated_frequency, raw_data_json) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) " +
            "ON CONFLICT (source, provider_list_code, published_date) DO UPDATE SET display_name = EXCLUDED.display_name, bestsellers_date = EXCLUDED.bestsellers_date, updated_frequency = EXCLUDED.updated_frequency, raw_data_json = EXCLUDED.raw_data_json, updated_at = now()",
            listId,
            "BESTSELLER_LIST",
            source,
            providerListId,
            providerListCode,
            displayName,
            bestsellersDate,
            publishedDate,
            updatedFrequency,
            rawListJson != null ? rawListJson.toString() : null
        );
        return Optional.of(listId);
    }

    public void upsertListMembership(String listId,
                                      String bookId,
                                      Integer position,
                                      Integer weeksOnList,
                                      String providerIsbn13,
                                      String providerIsbn10,
                                      String providerBookRef,
                                      JsonNode rawItemJson) {
        if (jdbcTemplate == null || listId == null || bookId == null) {
            return;
        }

        JdbcUtils.executeUpdate(
            jdbcTemplate,
            "INSERT INTO book_collections_join (id, collection_id, book_id, position, weeks_on_list, provider_isbn13, provider_isbn10, provider_book_ref, raw_item_json) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) " +
            "ON CONFLICT (collection_id, book_id) DO UPDATE SET position = EXCLUDED.position, weeks_on_list = EXCLUDED.weeks_on_list, provider_isbn13 = EXCLUDED.provider_isbn13, provider_isbn10 = EXCLUDED.provider_isbn10, provider_book_ref = EXCLUDED.provider_book_ref, raw_item_json = EXCLUDED.raw_item_json, updated_at = now()",
            net.findmybook.util.IdGenerator.generateLong(),
            listId,
            UUID.fromString(bookId),
            position,
            weeksOnList,
            providerIsbn13,
            providerIsbn10,
            providerBookRef,
            rawItemJson != null ? rawItemJson.toString() : null
        );
    }
}
