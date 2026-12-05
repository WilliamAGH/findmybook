package net.findmybook.model;

import java.util.Date;

/** Another edition or format of a book, as reported by a provider. */
public class Edition {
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
