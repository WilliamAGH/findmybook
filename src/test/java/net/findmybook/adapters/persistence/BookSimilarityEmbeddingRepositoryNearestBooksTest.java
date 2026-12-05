package net.findmybook.adapters.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/**
 * Proves the similar-books neighbor lookup is served by the qwen HNSW index and still fills its
 * limit when most index entries belong to another model version.
 */
@Testcontainers
class BookSimilarityEmbeddingRepositoryNearestBooksTest {

    private static final int VECTOR_DIMENSIONS = 2560;
    private static final int DECOY_COUNT = 60;
    private static final int ACTIVE_NEIGHBOR_COUNT = 5;
    private static final String ACTIVE_MODEL_VERSION = "qwen-active";
    private static final String DECOY_MODEL_VERSION = "qwen-retired";
    private static final String PROFILE_HASH = "a".repeat(64);
    private static final String QWEN_HNSW_INDEX = "idx_book_similarity_vectors_qwen_hnsw";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
        DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
        .withCopyToContainer(MountableFile.forHostPath(Path.of("migrations").toAbsolutePath()), "/migrations")
        .withCopyToContainer(MountableFile.forHostPath(Path.of("src/main/resources/schema.sql").toAbsolutePath()),
            "/docker-entrypoint-initdb.d/000-schema.sql");

    private static SqlRecordingJdbcTemplate jdbcTemplate;
    private static TransactionTemplate readOnlyTransaction;
    private static UUID anchorBookId;
    private static List<UUID> activeNeighborIdsByDistance;

    @BeforeAll
    static void seedVectors() {
        DataSource dataSource = new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbcTemplate = new SqlRecordingJdbcTemplate(dataSource);
        readOnlyTransaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        readOnlyTransaction.setReadOnly(true);

        anchorBookId = insertVector("anchor", ACTIVE_MODEL_VERSION, 0.0);
        // Decoys sit closer to the anchor than every active neighbor, so a non-iterative HNSW scan
        // (ef_search 40) returns only decoys and the model-version filter leaves nothing.
        IntStream.range(0, DECOY_COUNT)
            .forEach(index -> insertVector("decoy-" + index, DECOY_MODEL_VERSION, 0.01 + index * 0.001));
        activeNeighborIdsByDistance = new ArrayList<>();
        for (int index = 0; index < ACTIVE_NEIGHBOR_COUNT; index++) {
            activeNeighborIdsByDistance.add(insertVector("active-" + index, ACTIVE_MODEL_VERSION, 0.5 + index * 0.1));
        }
    }

    @Test
    void should_ReturnActiveNeighborsFromHnswIndex_When_CloserVectorsBelongToAnotherModelVersion() {
        BookSimilarityEmbeddingRepository repository =
            new BookSimilarityEmbeddingRepository(jdbcTemplate, new ObjectMapper());

        record LookupResult(List<UUID> neighborIds, String plan) {}
        LookupResult result = readOnlyTransaction.execute(status -> {
            // With a few dozen rows, scanning and sorting is cheapest. Production holds over 100,000
            // vectors per model version, where only an index that already yields distance order
            // avoids reading every vector; penalizing scans and sorts reproduces that choice, and a
            // query shape the HNSW index cannot order still falls back to a full sort.
            jdbcTemplate.execute("SET LOCAL enable_seqscan = off");
            jdbcTemplate.execute("SET LOCAL enable_sort = off");
            List<UUID> neighborIds = repository
                .findNearestBooks(anchorBookId, ACTIVE_MODEL_VERSION, PROFILE_HASH, ACTIVE_NEIGHBOR_COUNT)
                .stream()
                .map(BookSimilarityEmbeddingRepository.NearestBookRow::bookId)
                .toList();
            String plan = jdbcTemplate.queryForList(
                    "EXPLAIN " + jdbcTemplate.lastQuerySql, String.class, jdbcTemplate.lastQueryArguments)
                .stream()
                .collect(Collectors.joining("\n"));
            return new LookupResult(neighborIds, plan);
        });

        assertThat(result).isNotNull();
        assertThat(result.neighborIds()).containsExactlyElementsOf(activeNeighborIdsByDistance);
        assertThat(result.plan()).contains(QWEN_HNSW_INDEX);
    }

    @Test
    void should_ReturnNoNeighbors_When_AnchorHasNoVectorForModelVersion() {
        BookSimilarityEmbeddingRepository repository =
            new BookSimilarityEmbeddingRepository(jdbcTemplate, new ObjectMapper());

        List<BookSimilarityEmbeddingRepository.NearestBookRow> neighbors = readOnlyTransaction.execute(status ->
            repository.findNearestBooks(anchorBookId, "qwen-missing", PROFILE_HASH, ACTIVE_NEIGHBOR_COUNT));

        assertThat(neighbors).isEmpty();
    }

    private static UUID insertVector(String slug, String modelVersion, double angleRadians) {
        UUID bookId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO books(id, title, slug) VALUES (?, ?, ?)", bookId, slug, slug);
        String vectorLiteral = unitVectorLiteral(angleRadians);
        jdbcTemplate.update("""
            INSERT INTO book_similarity_vectors
              (book_id, profile_id, profile_hash, model, model_version, input_format, section_hash,
               section_input_hashes, embedding, qwen_4b_fp16)
            VALUES (?, 'profile', ?, 'qwen', ?, 'key_value', ?, '{}'::jsonb, ?::halfvec, ?::halfvec)
            """, bookId, PROFILE_HASH, modelVersion, PROFILE_HASH, vectorLiteral, vectorLiteral);
        return bookId;
    }

    private static String unitVectorLiteral(double angleRadians) {
        StringBuilder literal = new StringBuilder("[")
            .append(Math.cos(angleRadians)).append(',')
            .append(Math.sin(angleRadians));
        for (int dimension = 2; dimension < VECTOR_DIMENSIONS; dimension++) {
            literal.append(",0");
        }
        return literal.append(']').toString();
    }

    /** Records the repository's query so the test can read the plan Postgres chose for it. */
    private static final class SqlRecordingJdbcTemplate extends JdbcTemplate {
        private String lastQuerySql;
        private Object[] lastQueryArguments;

        private SqlRecordingJdbcTemplate(DataSource dataSource) {
            super(dataSource);
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            lastQuerySql = sql;
            lastQueryArguments = args;
            return super.query(sql, rowMapper, args);
        }
    }
}
