package net.findmybook.controller.dto;

import java.io.Serializable;
import java.util.Map;
import net.findmybook.support.qualifier.QualifierAttributes;

/** DTO representing a qualifier/tag assignment; attributes are snapshotted at construction. */
public record TagDto(String key, Map<String, Serializable> attributes) {
    public TagDto {
        attributes = QualifierAttributes.copyOf(attributes);
    }
}
