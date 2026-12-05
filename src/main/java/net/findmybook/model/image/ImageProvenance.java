package net.findmybook.model.image;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Captures cover-image provenance for audit and troubleshooting workflows.
 *
 * <p>The cover pipeline records each attempted source, the final selected image, and optional
 * raw Google Books response context so support tooling can explain why a cover was chosen.</p>
 */
public class ImageProvenance {

    private String bookId;
    private Object googleBooksApiResponse;
    private List<AttemptedSource> attemptedImageSources;
    private SelectedImage selectedImage;
    private Instant timestamp;

    /**
     * Creates a provenance record with the current creation timestamp.
     */
    public ImageProvenance() {
        this.timestamp = Instant.now();
    }

    public String getBookId() {
        return bookId;
    }

    public void setBookId(String bookId) {
        this.bookId = bookId;
    }

    public Object getGoogleBooksApiResponse() {
        return googleBooksApiResponse;
    }

    public void setGoogleBooksApiResponse(Object googleBooksApiResponse) {
        this.googleBooksApiResponse = googleBooksApiResponse;
    }

    public List<AttemptedSource> getAttemptedImageSources() {
        return attemptedImageSources;
    }

    public void setAttemptedImageSources(List<AttemptedSource> attemptedImageSources) {
        this.attemptedImageSources = attemptedImageSources;
    }

    public SelectedImage getSelectedImage() {
        return selectedImage;
    }

    public void setSelectedImage(SelectedImage selectedImage) {
        this.selectedImage = selectedImage;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Instant timestamp) {
        this.timestamp = timestamp;
    }

    /**
     * Describes one attempted image fetch from an external source.
     */
    public static class AttemptedSource {
        private ImageSourceName sourceName;
        private String urlAttempted;
        private ImageAttemptStatus status;
        private String failureReason;
        private Map<String, String> metadata;
        private String fetchedUrl;
        private String dimensions;

        /**
         * Creates an attempt entry before downstream processing enriches the result.
         *
         * @param sourceName image source identifier
         * @param urlAttempted URL requested from the source
         * @param status current attempt status
         */
        public AttemptedSource(ImageSourceName sourceName, String urlAttempted, ImageAttemptStatus status) {
            this.sourceName = sourceName;
            this.urlAttempted = urlAttempted;
            this.status = status;
        }

        public ImageSourceName getSourceName() {
            return sourceName;
        }

        public void setSourceName(ImageSourceName sourceName) {
            this.sourceName = sourceName;
        }

        public String getUrlAttempted() {
            return urlAttempted;
        }

        public void setUrlAttempted(String urlAttempted) {
            this.urlAttempted = urlAttempted;
        }

        public ImageAttemptStatus getStatus() {
            return status;
        }

        public void setStatus(ImageAttemptStatus status) {
            this.status = status;
        }

        public String getFailureReason() {
            return failureReason;
        }

        public void setFailureReason(String failureReason) {
            this.failureReason = failureReason;
        }

        public Map<String, String> getMetadata() {
            return metadata;
        }

        public void setMetadata(Map<String, String> metadata) {
            this.metadata = metadata;
        }

        public String getFetchedUrl() {
            return fetchedUrl;
        }

        public void setFetchedUrl(String fetchedUrl) {
            this.fetchedUrl = fetchedUrl;
        }

        public String getDimensions() {
            return dimensions;
        }

        public void setDimensions(String dimensions) {
            this.dimensions = dimensions;
        }
    }

    /**
     * Describes the final image selected for a book cover.
     */
    public static class SelectedImage {
        private ImageSourceName sourceName;
        private String finalUrl;
        private String resolution;
        private String dimensions;
        private String selectionReason;
        private String storageLocation;
        private String s3Key;

        public ImageSourceName getSourceName() {
            return sourceName;
        }

        public void setSourceName(ImageSourceName sourceName) {
            this.sourceName = sourceName;
        }

        public String getFinalUrl() {
            return finalUrl;
        }

        public void setFinalUrl(String finalUrl) {
            this.finalUrl = finalUrl;
        }

        public String getResolution() {
            return resolution;
        }

        public void setResolution(String resolution) {
            this.resolution = resolution;
        }

        public String getDimensions() {
            return dimensions;
        }

        public void setDimensions(String dimensions) {
            this.dimensions = dimensions;
        }

        public String getSelectionReason() {
            return selectionReason;
        }

        public void setSelectionReason(String selectionReason) {
            this.selectionReason = selectionReason;
        }

        public String getStorageLocation() {
            return storageLocation;
        }

        public void setStorageLocation(String storageLocation) {
            this.storageLocation = storageLocation;
        }

        public String getS3Key() {
            return s3Key;
        }

        public void setS3Key(String s3Key) {
            this.s3Key = s3Key;
        }
    }
}
