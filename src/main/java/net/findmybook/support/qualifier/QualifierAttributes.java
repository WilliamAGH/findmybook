package net.findmybook.support.qualifier;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Converts a stored qualifier value into the string-keyed attribute map exposed on tag payloads.
 */
public final class QualifierAttributes {

    private static final String SCALAR_ATTRIBUTE_KEY = "value";

    private QualifierAttributes() {
    }

    /**
     * Snapshots tag attributes so later changes to the caller's map cannot alter the holder.
     *
     * @param attributes attributes to copy, possibly null
     * @return unmodifiable copy that keeps insertion order and null values
     */
    public static Map<String, Serializable> copyOf(Map<String, Serializable> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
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
        requireSupported(qualifierValue);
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

    /**
     * Validates the canonical JSON-shaped value contract shared by qualifier and tag projections.
     * Unsupported values fail explicitly instead of disappearing or reaching API serialization.
     *
     * @param qualifierValue scalar, string-keyed map, or iterable qualifier value
     * @throws IllegalArgumentException when any value or nested member is not JSON-shaped
     */
    public static void requireSupported(Serializable qualifierValue) {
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
                requireSupported(serializableValue);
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
                requireSupported(serializableValue);
            });
            return;
        }
        throw new IllegalArgumentException(
            "Unsupported qualifier metadata type: " + qualifierValue.getClass().getName());
    }
}
