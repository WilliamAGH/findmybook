/**
 * Core book entity model containing all book metadata and cover image information
 *
 * Features:
 * - Represents books fetched from external sources like Google Books API
 * - Stores comprehensive book details including bibliographic data
 * - Tracks cover image metadata including resolution information
 * - Contains edition information for related formats of the same book
 */
package net.findmybook.model;

import net.findmybook.model.image.CoverImages;
import net.findmybook.util.ValidationUtils;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

public class Book {

    private String id;
    private String slug;
    private String title;
    private List<String> authors;
    private String description;
    private String s3ImagePath;
    private String externalImageUrl;
    private String isbn10;
    private String isbn13;
    private Date publishedDate;
    private List<String> categories;
    private List<CollectionAssignment> collections = new ArrayList<>();
    private Double averageRating;
    private Integer ratingsCount;
    private String rawRatingsData;
    private Boolean hasRatings;
    private Integer pageCount;
    private String language;
    private String publisher;
    private String infoLink;
    private String previewLink;
    private String purchaseLink;
    private Double listPrice;
    private String currencyCode;
    private String webReaderLink;
    private Boolean pdfAvailable;
    private Boolean epubAvailable;
    private Integer coverImageWidth;
    private Integer coverImageHeight;
    private Boolean isCoverHighResolution;
    private Boolean isCoverGrayscale;
    private Double heightCm;
    private Double widthCm;
    private Double thicknessCm;
    private Double weightGrams;
    private CoverImages coverImages;
    private Integer editionNumber;
    private List<Edition> otherEditions;
    private String asin;
    private Map<String, Serializable> qualifiers;
    private List<String> cachedRecommendationIds;
    private transient String rawJsonResponse;

    // Retrieval metadata for development mode tracking
    private transient String retrievedFrom; // "POSTGRES", "S3", "GOOGLE_BOOKS_API", "OPEN_LIBRARY_API", etc.
    private transient String dataSource; // "GOOGLE_BOOKS", "NYT", "OPEN_LIBRARY", etc.
    private transient Boolean inPostgres; // Whether this book is currently persisted in Postgres

    public Book() {
        this.otherEditions = new ArrayList<>();
        this.qualifiers = new HashMap<>();
        this.cachedRecommendationIds = new ArrayList<>();
    }

    /**
     * Creates a book from provider metadata while preserving the same author invariants as setter-based construction.
     */
    public Book(String id,
                String title,
                List<String> authors,
                String description,
                String s3ImagePath,
                String externalImageUrl) {
        this.id = id;
        this.title = title;
        setAuthors(authors);
        this.description = description;
        this.s3ImagePath = s3ImagePath;
        this.externalImageUrl = externalImageUrl;
        this.otherEditions = new ArrayList<>();
        this.qualifiers = new HashMap<>();
        this.cachedRecommendationIds = new ArrayList<>();
    }

    /**
     * Removes malformed provider author values before they reach API projections.
     *
     * @param authors provider-supplied author labels
     */
    public void setAuthors(List<String> authors) {
        this.authors = sanitizeTextEntries(authors);
    }

    /**
     * Keeps provider categories safe for immutable API projections.
     *
     * @param categories provider-supplied category labels
     */
    public void setCategories(List<String> categories) {
        this.categories = sanitizeTextEntries(categories);
    }

    /**
     * Returns collection assignments without exposing mutable provider state.
     *
     * @return immutable collection assignments
     */
    public List<CollectionAssignment> getCollections() {
        if (collections == null || collections.isEmpty()) {
            return List.of();
        }
        return List.copyOf(collections);
    }

    /**
     * Removes null provider assignments so immutable collection projections remain safe.
     *
     * @param collections provider-supplied collection assignments
     */
    public void setCollections(List<CollectionAssignment> collections) {
        if (collections == null || collections.isEmpty()) {
            this.collections = new ArrayList<>();
            return;
        }
        this.collections = collections.stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Adds one valid collection assignment while preserving the collection invariant.
     *
     * @param assignment collection membership to retain
     */
    public void addCollection(CollectionAssignment assignment) {
        if (assignment == null) {
            return;
        }
        if (this.collections == null) {
            this.collections = new ArrayList<>();
        }
        this.collections.add(assignment);
    }


    /**
     * Drops absent qualifier entries and rejects values outside the supported JSON value contract.
     *
     * @param qualifiers provider-supplied qualifier metadata
     */
    public void setQualifiers(Map<String, ?> qualifiers) {
        Map<String, Serializable> sanitizedQualifiers = new HashMap<>();
        if (qualifiers == null || qualifiers.isEmpty()) {
            this.qualifiers = sanitizedQualifiers;
            return;
        }
        qualifiers.forEach((qualifierKey, qualifierValue) -> {
            if (qualifierKey == null || qualifierKey.isBlank() || qualifierValue == null) {
                return;
            }
            if (!(qualifierValue instanceof Serializable serializableValue)) {
                throw new IllegalArgumentException(
                    "Unsupported qualifier metadata type: " + qualifierValue.getClass().getName());
            }
            requireSupportedQualifierValue(serializableValue);
            sanitizedQualifiers.put(qualifierKey, serializableValue);
        });
        this.qualifiers = sanitizedQualifiers;
    }

    /**
     * Adds a qualifier only when both its key and serializable value can be represented downstream.
     *
     * @param key qualifier key
     * @param value qualifier value
     */
    public void addQualifier(String key, Serializable value) {
        if (key == null || key.isBlank() || value == null) {
            return;
        }
        if (this.qualifiers == null) {
            this.qualifiers = new HashMap<>();
        }
        requireSupportedQualifierValue(value);
        this.qualifiers.put(key, value);
    }

    /**
     * Validates the canonical JSON-shaped value contract shared by qualifier and tag projections.
     * Unsupported values fail explicitly instead of disappearing or reaching API serialization.
     *
     * @param qualifierValue scalar, string-keyed map, or iterable qualifier value
     * @throws IllegalArgumentException when any value or nested member is not JSON-shaped
     */
    public static void requireSupportedQualifierValue(Serializable qualifierValue) {
        if (qualifierValue instanceof String || qualifierValue instanceof Boolean) {
            return;
        }
        if (qualifierValue instanceof Number number) {
            if ((number instanceof Double doubleValue && !Double.isFinite(doubleValue))
                    || (number instanceof Float floatValue && !Float.isFinite(floatValue))) {
                throw new IllegalArgumentException("Qualifier numeric metadata must be finite");
            }
            return;
        }
        if (qualifierValue instanceof Map<?, ?> mapValue) {
            mapValue.forEach((nestedKey, nestedValue) -> {
                if (!(nestedKey instanceof String)) {
                    throw new IllegalArgumentException("Qualifier metadata map keys must be strings");
                }
                if (nestedValue == null) {
                    return;
                }
                if (!(nestedValue instanceof Serializable serializableValue)) {
                    throw new IllegalArgumentException(
                        "Unsupported nested qualifier metadata type: " + nestedValue.getClass().getName());
                }
                requireSupportedQualifierValue(serializableValue);
            });
            return;
        }
        if (qualifierValue instanceof Iterable<?> iterableValue) {
            iterableValue.forEach(nestedValue -> {
                if (nestedValue == null) {
                    return;
                }
                if (!(nestedValue instanceof Serializable serializableValue)) {
                    throw new IllegalArgumentException(
                        "Unsupported nested qualifier metadata type: " + nestedValue.getClass().getName());
                }
                requireSupportedQualifierValue(serializableValue);
            });
            return;
        }
        throw new IllegalArgumentException(
            "Unsupported qualifier metadata type: " + qualifierValue.getClass().getName());
    }

    public boolean hasQualifier(String key) {
        return this.qualifiers != null && this.qualifiers.containsKey(key);
    }

    /**
     * Normalizes cached recommendation identifiers before immutable DTO copies consume them.
     *
     * @param cachedRecommendationIds recommendation identifiers from persistence or a provider
     */
    public void setCachedRecommendationIds(List<String> cachedRecommendationIds) {
        this.cachedRecommendationIds = sanitizeTextEntries(cachedRecommendationIds);
    }

    /**
     * Adds distinct, nonblank recommendation identifiers without violating the cached-ID invariant.
     *
     * @param newRecommendationIds recommendation identifiers to merge
     */
    public void addRecommendationIds(List<String> newRecommendationIds) {
        if (newRecommendationIds == null || newRecommendationIds.isEmpty()) {
            return;
        }
        if (this.cachedRecommendationIds == null) {
            this.cachedRecommendationIds = new ArrayList<>();
        }
        for (String recommendationId : newRecommendationIds) {
            if (recommendationId == null) {
                continue;
            }
            String normalizedRecommendationId = recommendationId.trim();
            if (!normalizedRecommendationId.isEmpty() && !this.cachedRecommendationIds.contains(normalizedRecommendationId)) {
                this.cachedRecommendationIds.add(normalizedRecommendationId);
            }
        }
    }

    /**
     * Keeps edition projections free of null entries from provider payloads.
     *
     * @param otherEditions provider-supplied edition metadata
     */
    public void setOtherEditions(List<Edition> otherEditions) {
        if (otherEditions == null || otherEditions.isEmpty()) {
            this.otherEditions = new ArrayList<>();
            return;
        }
        this.otherEditions = otherEditions.stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(ArrayList::new));
    }

    private static List<String> sanitizeTextEntries(List<String> textEntries) {
        if (textEntries == null || textEntries.isEmpty()) {
            return new ArrayList<>();
        }
        return textEntries.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(textEntry -> !textEntry.isEmpty())
            .collect(Collectors.toCollection(ArrayList::new));
    }

    public void setPublisher(String publisher) {
        this.publisher = ValidationUtils.stripWrappingQuotes(publisher);
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSlug() {
        return slug;
    }

    public void setSlug(String slug) {
        this.slug = slug;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public List<String> getAuthors() {
        return authors;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getS3ImagePath() {
        return s3ImagePath;
    }

    public void setS3ImagePath(String s3ImagePath) {
        this.s3ImagePath = s3ImagePath;
    }

    public String getExternalImageUrl() {
        return externalImageUrl;
    }

    public void setExternalImageUrl(String externalImageUrl) {
        this.externalImageUrl = externalImageUrl;
    }

    public String getIsbn10() {
        return isbn10;
    }

    public void setIsbn10(String isbn10) {
        this.isbn10 = isbn10;
    }

    public String getIsbn13() {
        return isbn13;
    }

    public void setIsbn13(String isbn13) {
        this.isbn13 = isbn13;
    }

    public Date getPublishedDate() {
        return publishedDate;
    }

    public void setPublishedDate(Date publishedDate) {
        this.publishedDate = publishedDate;
    }

    public List<String> getCategories() {
        return categories;
    }

    public Double getAverageRating() {
        return averageRating;
    }

    public void setAverageRating(Double averageRating) {
        this.averageRating = averageRating;
    }

    public Integer getRatingsCount() {
        return ratingsCount;
    }

    public void setRatingsCount(Integer ratingsCount) {
        this.ratingsCount = ratingsCount;
    }

    public String getRawRatingsData() {
        return rawRatingsData;
    }

    public void setRawRatingsData(String rawRatingsData) {
        this.rawRatingsData = rawRatingsData;
    }

    public Boolean getHasRatings() {
        return hasRatings;
    }

    public void setHasRatings(Boolean hasRatings) {
        this.hasRatings = hasRatings;
    }

    public Integer getPageCount() {
        return pageCount;
    }

    public void setPageCount(Integer pageCount) {
        this.pageCount = pageCount;
    }

    public String getLanguage() {
        return language;
    }

    public void setLanguage(String language) {
        this.language = language;
    }

    public String getPublisher() {
        return publisher;
    }

    public String getInfoLink() {
        return infoLink;
    }

    public void setInfoLink(String infoLink) {
        this.infoLink = infoLink;
    }

    public String getPreviewLink() {
        return previewLink;
    }

    public void setPreviewLink(String previewLink) {
        this.previewLink = previewLink;
    }

    public String getPurchaseLink() {
        return purchaseLink;
    }

    public void setPurchaseLink(String purchaseLink) {
        this.purchaseLink = purchaseLink;
    }

    public Double getListPrice() {
        return listPrice;
    }

    public void setListPrice(Double listPrice) {
        this.listPrice = listPrice;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public void setCurrencyCode(String currencyCode) {
        this.currencyCode = currencyCode;
    }

    public String getWebReaderLink() {
        return webReaderLink;
    }

    public void setWebReaderLink(String webReaderLink) {
        this.webReaderLink = webReaderLink;
    }

    public Boolean getPdfAvailable() {
        return pdfAvailable;
    }

    public void setPdfAvailable(Boolean pdfAvailable) {
        this.pdfAvailable = pdfAvailable;
    }

    public Boolean getEpubAvailable() {
        return epubAvailable;
    }

    public void setEpubAvailable(Boolean epubAvailable) {
        this.epubAvailable = epubAvailable;
    }

    public Integer getCoverImageWidth() {
        return coverImageWidth;
    }

    public void setCoverImageWidth(Integer coverImageWidth) {
        this.coverImageWidth = coverImageWidth;
    }

    public Integer getCoverImageHeight() {
        return coverImageHeight;
    }

    public void setCoverImageHeight(Integer coverImageHeight) {
        this.coverImageHeight = coverImageHeight;
    }

    public Boolean getIsCoverHighResolution() {
        return isCoverHighResolution;
    }

    public void setIsCoverHighResolution(Boolean isCoverHighResolution) {
        this.isCoverHighResolution = isCoverHighResolution;
    }

    public Boolean getIsCoverGrayscale() {
        return isCoverGrayscale;
    }

    public void setIsCoverGrayscale(Boolean isCoverGrayscale) {
        this.isCoverGrayscale = isCoverGrayscale;
    }

    public Double getHeightCm() {
        return heightCm;
    }

    public void setHeightCm(Double heightCm) {
        this.heightCm = heightCm;
    }

    public Double getWidthCm() {
        return widthCm;
    }

    public void setWidthCm(Double widthCm) {
        this.widthCm = widthCm;
    }

    public Double getThicknessCm() {
        return thicknessCm;
    }

    public void setThicknessCm(Double thicknessCm) {
        this.thicknessCm = thicknessCm;
    }

    public Double getWeightGrams() {
        return weightGrams;
    }

    public void setWeightGrams(Double weightGrams) {
        this.weightGrams = weightGrams;
    }

    public CoverImages getCoverImages() {
        return coverImages;
    }

    public void setCoverImages(CoverImages coverImages) {
        this.coverImages = coverImages;
    }

    public Integer getEditionNumber() {
        return editionNumber;
    }

    public void setEditionNumber(Integer editionNumber) {
        this.editionNumber = editionNumber;
    }

    public List<Edition> getOtherEditions() {
        return otherEditions;
    }

    public String getAsin() {
        return asin;
    }

    public void setAsin(String asin) {
        this.asin = asin;
    }

    public Map<String, Serializable> getQualifiers() {
        return qualifiers;
    }

    public List<String> getCachedRecommendationIds() {
        return cachedRecommendationIds;
    }

    public String getRawJsonResponse() {
        return rawJsonResponse;
    }

    public void setRawJsonResponse(String rawJsonResponse) {
        this.rawJsonResponse = rawJsonResponse;
    }

    public String getRetrievedFrom() {
        return retrievedFrom;
    }

    public void setRetrievedFrom(String retrievedFrom) {
        this.retrievedFrom = retrievedFrom;
    }

    public String getDataSource() {
        return dataSource;
    }

    public void setDataSource(String dataSource) {
        this.dataSource = dataSource;
    }

    public Boolean getInPostgres() {
        return inPostgres;
    }

    public void setInPostgres(Boolean inPostgres) {
        this.inPostgres = inPostgres;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof Book otherBook && Objects.equals(id, otherBook.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Override
    public String toString() {
        return "Book{" +
            "id='" + id + '\'' +
            ", title='" + title + '\'' +
            ", authors=" + authors +
            ", otherEditionsCount=" + (otherEditions != null ? otherEditions.size() : 0) +
            '}';
    }

    public static class CollectionAssignment {
        private String collectionId;
        private String name;
        private String collectionType;
        private Integer rank;
        private String source;

        public CollectionAssignment() {
        }

        public CollectionAssignment(String collectionId, String name, String collectionType, Integer rank, String source) {
            this.collectionId = collectionId;
            this.name = name;
            this.collectionType = collectionType;
            this.rank = rank;
            this.source = source;
        }

        public String getCollectionId() {
            return collectionId;
        }

        public void setCollectionId(String collectionId) {
            this.collectionId = collectionId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getCollectionType() {
            return collectionType;
        }

        public void setCollectionType(String collectionType) {
            this.collectionType = collectionType;
        }

        public Integer getRank() {
            return rank;
        }

        public void setRank(Integer rank) {
            this.rank = rank;
        }

        public String getSource() {
            return source;
        }

        public void setSource(String source) {
            this.source = source;
        }
    }

    public static class Edition {
        private String googleBooksId;
        private String type;
        private String identifier;
        private String editionIsbn10;
        private String editionIsbn13;
        private Date publishedDate;
        private String coverImageUrl;

        public Edition() {
        }

        public Edition(String googleBooksId, String type, String identifier, String editionIsbn10, String editionIsbn13, Date publishedDate, String coverImageUrl) {
            this.googleBooksId = googleBooksId;
            this.type = type;
            this.identifier = identifier;
            this.editionIsbn10 = editionIsbn10;
            this.editionIsbn13 = editionIsbn13;
            this.publishedDate = publishedDate;
            this.coverImageUrl = coverImageUrl;
        }

        public String getGoogleBooksId() {
            return googleBooksId;
        }

        public void setGoogleBooksId(String googleBooksId) {
            this.googleBooksId = googleBooksId;
        }

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getIdentifier() {
            return identifier;
        }

        public void setIdentifier(String identifier) {
            this.identifier = identifier;
        }

        public String getEditionIsbn10() {
            return editionIsbn10;
        }

        public void setEditionIsbn10(String editionIsbn10) {
            this.editionIsbn10 = editionIsbn10;
        }

        public String getEditionIsbn13() {
            return editionIsbn13;
        }

        public void setEditionIsbn13(String editionIsbn13) {
            this.editionIsbn13 = editionIsbn13;
        }

        public Date getPublishedDate() {
            return publishedDate;
        }

        public void setPublishedDate(Date publishedDate) {
            this.publishedDate = publishedDate;
        }

        public String getCoverImageUrl() {
            return coverImageUrl;
        }

        public void setCoverImageUrl(String coverImageUrl) {
            this.coverImageUrl = coverImageUrl;
        }
    }
}
