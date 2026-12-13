package com.pulse.statusagent.importer;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;

public final class TaskImportDeduplicator {
    private TaskImportDeduplicator() {}

    public static <T> List<T> keepLastByTaskId(List<T> rows, Function<T, String> taskId) {
        var unique = new LinkedHashMap<String, T>();
        for (T row : rows) {
            String key = taskId.apply(row);
            if (key == null || key.isBlank()) unique.put("\u0000" + unique.size(), row);
            else unique.put(key.trim().toLowerCase(java.util.Locale.ROOT), row);
        }
        return List.copyOf(unique.values());
    }
}
