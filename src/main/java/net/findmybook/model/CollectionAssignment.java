package net.findmybook.model;

/** Collection membership of a book, such as a bestseller list, with its rank and source. */
public class CollectionAssignment {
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
