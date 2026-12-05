package net.findmybook.mapper;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import net.findmybook.dto.BookAggregate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleBooksMapperTest {

    private GoogleBooksMapper mapper;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        mapper = new GoogleBooksMapper();
        objectMapper = new ObjectMapper();
    }

    @Test
    void map_populatesCoreFieldsFromVolumeInfo() {
        JsonNode json = loadFixture("/fixtures/google-books-sample.json");

        BookAggregate aggregate = mapper.map(json);

        assertThat(aggregate).isNotNull();
        assertThat(aggregate.title()).isEqualTo("The Google Story (2018 Updated Edition)");
        assertThat(aggregate.subtitle()).isEqualTo("Inside the Hottest Business, Media, and Technology Success of Our Time");
        assertThat(aggregate.publisher()).isEqualTo("Random House Publishing Group");
        assertThat(aggregate.pageCount()).isEqualTo(384);
    }

    @Test
    void map_extractsIdsAuthorsAndCategories() {
        JsonNode json = loadFixture("/fixtures/google-books-sample.json");

        BookAggregate aggregate = mapper.map(json);

        assertThat(aggregate.isbn13()).isEqualTo("9780440335702");
        assertThat(aggregate.isbn10()).isEqualTo("0440335701");
        assertThat(aggregate.authors())
            .containsExactly("David A. Vise", "Mark Malseed");
        assertThat(aggregate.categories())
            .containsExactly(
                "Business & Economics",
                "Entrepreneurship",
                "Computers",
                "Information Technology",
                "History",
                "Modern",
                "20th Century",
                "General"
            );
    }

    @Test
    void should_PreserveProviderAuthorLabel_When_MappingGoogleBooksVolume() {
        var volume = objectMapper.createObjectNode();
        volume.put("id", "raw-author-fixture");
        var volumeInfo = volume.putObject("volumeInfo");
        volumeInfo.put("title", "Raw Author Fixture");
        volumeInfo.putArray("authors")
            .add("\"JANE DOE\",")
            .add("   ");

        BookAggregate aggregate = mapper.map(volume);

        assertThat(aggregate).isNotNull();
        assertThat(aggregate.authors()).containsExactly("\"JANE DOE\",");
    }

    @Test
    void map_populatesExternalIdentifiersAndImages() {
        JsonNode json = loadFixture("/fixtures/google-books-sample.json");

        BookAggregate aggregate = mapper.map(json);
        BookAggregate.ExternalIdentifiers ids = aggregate.identifiers();

        assertThat(ids).isNotNull();
        assertThat(ids.source()).isEqualTo("GOOGLE_BOOKS");
        assertThat(ids.externalId()).isEqualTo("zyTCAlFPjgYC");
        assertThat(ids.imageLinks())
            .containsKeys("smallThumbnail", "thumbnail", "large");
        assertThat(ids.averageRating()).isEqualTo(4.0);
        assertThat(ids.ratingsCount()).isEqualTo(4);
    }

    @Test
    void map_extractsDimensionsWhenPresent() {
        JsonNode json = loadFixture("/fixtures/google-books-sample.json");

        BookAggregate aggregate = mapper.map(json);
        BookAggregate.Dimensions dimensions = aggregate.dimensions();

        assertThat(dimensions).isNotNull();
        assertThat(dimensions.height()).isEqualTo("24.00 cm");
        assertThat(dimensions.width()).isNull();
        assertThat(dimensions.thickness()).isNull();
    }

    @Test
    void map_returnsNullWhenVolumeInfoMissing() {
        JsonNode invalid = objectMapper.createObjectNode();

        BookAggregate aggregate = mapper.map(invalid);

        assertThat(aggregate).isNull();
    }

    private JsonNode loadFixture(String path) {
        try (InputStream stream = getClass().getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("Fixture not found: " + path);
            }
            return objectMapper.readTree(stream);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load fixture: " + path, e);
        }
    }
}
