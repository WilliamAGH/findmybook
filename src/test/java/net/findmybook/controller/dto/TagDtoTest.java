package net.findmybook.controller.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TagDtoTest {

    @Test
    void should_KeepSnapshotOrderAndNullValues_When_SourceMapChangesAfterConstruction() {
        Map<String, Serializable> source = new LinkedHashMap<>();
        source.put("zeta", "z");
        source.put("alpha", null);
        TagDto tag = new TagDto("key", source);
        int hashBefore = tag.hashCode();

        source.put("late", "x");
        source.remove("zeta");

        assertThat(tag.attributes()).containsOnlyKeys("zeta", "alpha");
        assertThat(tag.attributes().keySet()).containsExactly("zeta", "alpha");
        assertThat(tag.attributes()).containsEntry("alpha", null);
        assertThat(tag.hashCode()).isEqualTo(hashBefore);
        assertThatThrownBy(() -> tag.attributes().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }
}
