package net.findmybook.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Provider book data at the persistence boundary, ready for canonical UPSERT.
 * <p>
 * This DTO represents a book with all necessary data to persist to the following tables:
 * - books
 * - authors
 * - book_authors_join
 * - book_external_ids
 * - book_collections_join (categories)
 * <p>
 * Mappers preserve provider-owned labels while persistence canonicalizes governed identities.
 */
public record BookAggregate(
    // Core book data
    String title,
    String subtitle,
    String description,
    String isbn13,
    String isbn10,
    LocalDate publishedDate,
    String language,
    String publisher,
    Integer pageCount,

    // Raw provider author labels; persistence owns canonicalization and deduplication.
    List<String> authors,

    // Categories/genres
    List<String> categories,

    // External identifiers and provider-specific metadata
    ExternalIdentifiers identifiers,

    // Physical dimensions (from Google Books API volumeInfo.dimensions)
    Dimensions dimensions,

    // Edition information (derived from various sources)
    Integer editionNumber
) {

    /** Starts a builder with every component unset. */
    public static Builder builder() {
        return new Builder();
    }

    /** Fluent builder that assembles one {@link BookAggregate}. */
    public static final class Builder {
        private String title;
        private String subtitle;
        private String description;
        private String isbn13;
        private String isbn10;
        private LocalDate publishedDate;
        private String language;
        private String publisher;
        private Integer pageCount;
        private List<String> authors;
        private List<String> categories;
        private ExternalIdentifiers identifiers;
        private Dimensions dimensions;
        private Integer editionNumber;

        private Builder() {
        }

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder subtitle(String subtitle) {
            this.subtitle = subtitle;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder isbn13(String isbn13) {
            this.isbn13 = isbn13;
            return this;
        }

        public Builder isbn10(String isbn10) {
            this.isbn10 = isbn10;
            return this;
        }

        public Builder publishedDate(LocalDate publishedDate) {
            this.publishedDate = publishedDate;
            return this;
        }

        public Builder language(String language) {
            this.language = language;
            return this;
        }

        public Builder publisher(String publisher) {
            this.publisher = publisher;
            return this;
        }

        public Builder pageCount(Integer pageCount) {
            this.pageCount = pageCount;
            return this;
        }

        public Builder authors(List<String> authors) {
            this.authors = authors;
            return this;
        }

        public Builder categories(List<String> categories) {
            this.categories = categories;
            return this;
        }

        public Builder identifiers(ExternalIdentifiers identifiers) {
            this.identifiers = identifiers;
            return this;
        }

        public Builder dimensions(Dimensions dimensions) {
            this.dimensions = dimensions;
            return this;
        }

        public Builder editionNumber(Integer editionNumber) {
            this.editionNumber = editionNumber;
            return this;
        }

        public BookAggregate build() {
            return new BookAggregate(
                title,
                subtitle,
                description,
                isbn13,
                isbn10,
                publishedDate,
                language,
                publisher,
                pageCount,
                authors,
                categories,
                identifiers,
                dimensions,
                editionNumber
            );
        }
    }

    /**
     * External provider identifiers and metadata.
     * Maps to book_external_ids table.
     */
    public record ExternalIdentifiers(
        // Primary identifiers
        String source,              // 'GOOGLE_BOOKS', 'OPEN_LIBRARY', 'AMAZON', etc.
        String externalId,          // Provider's primary ID

        // Provider ISBNs (may differ from canonical)
        String providerIsbn10,
        String providerIsbn13,

        // Links
        String infoLink,
        String previewLink,
        String webReaderLink,
        String purchaseLink,
        String canonicalVolumeLink,

        // Ratings and reviews
        Double averageRating,
        Integer ratingsCount,
        Integer reviewCount,

        // Availability
        Boolean isEbook,
        Boolean pdfAvailable,
        Boolean epubAvailable,
        Boolean embeddable,
        Boolean publicDomain,
        String viewability,         // 'FULL', 'PARTIAL', 'NO_PAGES', 'ALL_PAGES'
        Boolean textReadable,
        Boolean imageReadable,

        // Content metadata
        String printType,           // 'BOOK', 'MAGAZINE'
        String maturityRating,      // 'NOT_MATURE', 'MATURE'
        String contentVersion,
        String textToSpeechPermission,

        // Sale information
        String saleability,         // 'FOR_SALE', 'NOT_FOR_SALE', 'FREE'
        String countryCode,
        Boolean isEbookForSale,
        Double listPrice,
        Double retailPrice,
        String currencyCode,

        // Work identifiers (for clustering editions)
        String oclcWorkId,
        String openlibraryWorkId,
        String goodreadsWorkId,
        String googleCanonicalId,

        // Image URLs
        Map<String, String> imageLinks // Key: imageType, Value: URL
    ) {

        /** Starts a builder with every component unset. */
        public static Builder builder() {
            return new Builder();
        }

        /** Fluent builder that assembles one {@link ExternalIdentifiers}. */
        public static final class Builder {
            private String source;
            private String externalId;
            private String providerIsbn10;
            private String providerIsbn13;
            private String infoLink;
            private String previewLink;
            private String webReaderLink;
            private String purchaseLink;
            private String canonicalVolumeLink;
            private Double averageRating;
            private Integer ratingsCount;
            private Integer reviewCount;
            private Boolean isEbook;
            private Boolean pdfAvailable;
            private Boolean epubAvailable;
            private Boolean embeddable;
            private Boolean publicDomain;
            private String viewability;
            private Boolean textReadable;
            private Boolean imageReadable;
            private String printType;
            private String maturityRating;
            private String contentVersion;
            private String textToSpeechPermission;
            private String saleability;
            private String countryCode;
            private Boolean isEbookForSale;
            private Double listPrice;
            private Double retailPrice;
            private String currencyCode;
            private String oclcWorkId;
            private String openlibraryWorkId;
            private String goodreadsWorkId;
            private String googleCanonicalId;
            private Map<String, String> imageLinks;

            private Builder() {
            }

            public Builder source(String source) {
                this.source = source;
                return this;
            }

            public Builder externalId(String externalId) {
                this.externalId = externalId;
                return this;
            }

            public Builder providerIsbn10(String providerIsbn10) {
                this.providerIsbn10 = providerIsbn10;
                return this;
            }

            public Builder providerIsbn13(String providerIsbn13) {
                this.providerIsbn13 = providerIsbn13;
                return this;
            }

            public Builder infoLink(String infoLink) {
                this.infoLink = infoLink;
                return this;
            }

            public Builder previewLink(String previewLink) {
                this.previewLink = previewLink;
                return this;
            }

            public Builder webReaderLink(String webReaderLink) {
                this.webReaderLink = webReaderLink;
                return this;
            }

            public Builder purchaseLink(String purchaseLink) {
                this.purchaseLink = purchaseLink;
                return this;
            }

            public Builder canonicalVolumeLink(String canonicalVolumeLink) {
                this.canonicalVolumeLink = canonicalVolumeLink;
                return this;
            }

            public Builder averageRating(Double averageRating) {
                this.averageRating = averageRating;
                return this;
            }

            public Builder ratingsCount(Integer ratingsCount) {
                this.ratingsCount = ratingsCount;
                return this;
            }

            public Builder reviewCount(Integer reviewCount) {
                this.reviewCount = reviewCount;
                return this;
            }

            public Builder isEbook(Boolean isEbook) {
                this.isEbook = isEbook;
                return this;
            }

            public Builder pdfAvailable(Boolean pdfAvailable) {
                this.pdfAvailable = pdfAvailable;
                return this;
            }

            public Builder epubAvailable(Boolean epubAvailable) {
                this.epubAvailable = epubAvailable;
                return this;
            }

            public Builder embeddable(Boolean embeddable) {
                this.embeddable = embeddable;
                return this;
            }

            public Builder publicDomain(Boolean publicDomain) {
                this.publicDomain = publicDomain;
                return this;
            }

            public Builder viewability(String viewability) {
                this.viewability = viewability;
                return this;
            }

            public Builder textReadable(Boolean textReadable) {
                this.textReadable = textReadable;
                return this;
            }

            public Builder imageReadable(Boolean imageReadable) {
                this.imageReadable = imageReadable;
                return this;
            }

            public Builder printType(String printType) {
                this.printType = printType;
                return this;
            }

            public Builder maturityRating(String maturityRating) {
                this.maturityRating = maturityRating;
                return this;
            }

            public Builder contentVersion(String contentVersion) {
                this.contentVersion = contentVersion;
                return this;
            }

            public Builder textToSpeechPermission(String textToSpeechPermission) {
                this.textToSpeechPermission = textToSpeechPermission;
                return this;
            }

            public Builder saleability(String saleability) {
                this.saleability = saleability;
                return this;
            }

            public Builder countryCode(String countryCode) {
                this.countryCode = countryCode;
                return this;
            }

            public Builder isEbookForSale(Boolean isEbookForSale) {
                this.isEbookForSale = isEbookForSale;
                return this;
            }

            public Builder listPrice(Double listPrice) {
                this.listPrice = listPrice;
                return this;
            }

            public Builder retailPrice(Double retailPrice) {
                this.retailPrice = retailPrice;
                return this;
            }

            public Builder currencyCode(String currencyCode) {
                this.currencyCode = currencyCode;
                return this;
            }

            public Builder oclcWorkId(String oclcWorkId) {
                this.oclcWorkId = oclcWorkId;
                return this;
            }

            public Builder openlibraryWorkId(String openlibraryWorkId) {
                this.openlibraryWorkId = openlibraryWorkId;
                return this;
            }

            public Builder goodreadsWorkId(String goodreadsWorkId) {
                this.goodreadsWorkId = goodreadsWorkId;
                return this;
            }

            public Builder googleCanonicalId(String googleCanonicalId) {
                this.googleCanonicalId = googleCanonicalId;
                return this;
            }

            public Builder imageLinks(Map<String, String> imageLinks) {
                this.imageLinks = imageLinks;
                return this;
            }

            public ExternalIdentifiers build() {
                return new ExternalIdentifiers(
                    source,
                    externalId,
                    providerIsbn10,
                    providerIsbn13,
                    infoLink,
                    previewLink,
                    webReaderLink,
                    purchaseLink,
                    canonicalVolumeLink,
                    averageRating,
                    ratingsCount,
                    reviewCount,
                    isEbook,
                    pdfAvailable,
                    epubAvailable,
                    embeddable,
                    publicDomain,
                    viewability,
                    textReadable,
                    imageReadable,
                    printType,
                    maturityRating,
                    contentVersion,
                    textToSpeechPermission,
                    saleability,
                    countryCode,
                    isEbookForSale,
                    listPrice,
                    retailPrice,
                    currencyCode,
                    oclcWorkId,
                    openlibraryWorkId,
                    goodreadsWorkId,
                    googleCanonicalId,
                    imageLinks
                );
            }
        }
    }

    /**
     * Physical dimensions of the book.
     * Maps to book_dimensions table.
     */
    public record Dimensions(
        String height,      // e.g., "24.00 cm" from Google Books
        String width,       // e.g., "16.00 cm"
        String thickness   // e.g., "2.50 cm"
    ) {

        /** Starts a builder with every component unset. */
        public static Builder builder() {
            return new Builder();
        }

        /** Fluent builder that assembles one {@link Dimensions}. */
        public static final class Builder {
            private String height;
            private String width;
            private String thickness;

            private Builder() {
            }

            public Builder height(String height) {
                this.height = height;
                return this;
            }

            public Builder width(String width) {
                this.width = width;
                return this;
            }

            public Builder thickness(String thickness) {
                this.thickness = thickness;
                return this;
            }

            public Dimensions build() {
                return new Dimensions(height, width, thickness);
            }
        }
    }
}
