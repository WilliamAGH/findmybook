package net.findmybook.support.qualifier;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.findmybook.model.Book;

/**
 * Converts a stored qualifier value into the string-keyed attribute map exposed on tag payloads.
 */
public final class QualifierAttributes {

    private static final String SCALAR_ATTRIBUTE_KEY = "value";

    private QualifierAttributes() {
    }

    /**
     * Expands a qualifier value into attributes: a map keeps its entries, any other supported value becomes a
     * single {@code value} attribute.
     *
     * @param qualifierValue supported qualifier value, possibly null
     * @return unmodifiable attributes in the source iteration order
     * @throws IllegalStateException when the value or a nested attribute is not serializable
     */
    public static Map<String, Serializable> from(Serializable qualifierValue) {
        if (qualifierValue == null) {
            return Map.of();
        }
        Book.requireSupportedQualifierValue(qualifierValue);
        if (qualifierValue instanceof Map<?, ?> mapValue) {
            Map<String, Serializable> attributes = new LinkedHashMap<>();
            mapValue.forEach((attributeKey, attributeValue) -> {
                if (attributeKey == null) {
                    return;
                }
                if (attributeValue != null && !(attributeValue instanceof Serializable)) {
                    throw new IllegalStateException(
                        "Unsupported tag attribute value type: " + attributeValue.getClass().getName());
                }
                attributes.put(attributeKey.toString(), (Serializable) attributeValue);
            });
            return Collections.unmodifiableMap(attributes);
        }
        return Map.of(SCALAR_ATTRIBUTE_KEY, qualifierValue);
    }
}
