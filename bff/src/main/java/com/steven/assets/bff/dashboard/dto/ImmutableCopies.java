package com.steven.assets.bff.dashboard.dto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 上游欄位可能為 null，{@code List.copyOf}／{@code Map.copyOf} 會拋例外，因此改用保留 null 與順序的不可變複本。 */
final class ImmutableCopies {
    private ImmutableCopies() {}

    static <T> List<T> list(List<? extends T> source) {
        return source == null ? null : Collections.unmodifiableList(new ArrayList<>(source));
    }

    static Map<String, Object> map(Map<String, Object> source) {
        return source == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    static List<Map<String, Object>> rows(List<Map<String, Object>> source) {
        return source == null ? null : list(source.stream().map(ImmutableCopies::map).toList());
    }
}
