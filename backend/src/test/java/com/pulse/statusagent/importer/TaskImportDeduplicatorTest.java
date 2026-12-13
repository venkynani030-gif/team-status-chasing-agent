package com.pulse.statusagent.importer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaskImportDeduplicatorTest {
    private record Row(String taskId, String title) {}

    @Test
    void reimportOfATaskIdKeepsOnlyTheLatestRowRegardlessOfCase() {
        var rows = List.of(new Row("TASK-1", "Old title"), new Row("task-1", "Refreshed title"),
                new Row("TASK-2", "Another task"));

        var result = TaskImportDeduplicator.keepLastByTaskId(rows, Row::taskId);

        assertEquals(List.of(new Row("task-1", "Refreshed title"), new Row("TASK-2", "Another task")), result);
    }
}
