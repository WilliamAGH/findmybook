package net.findmybook.controller.dto;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;

/** DTO representing a qualifier/tag assignment; callers hand over ownership of the attribute map. */
public record TagDto(String key, Map<String, Serializable> attributes) {
    public TagDto {
        attributes = attributes == null || attributes.isEmpty()
            ? Map.of()
            : Collections.unmodifiableMap(attributes);
    }
}
