package com.pulse.statusagent.importer;

import com.pulse.statusagent.agent.TeamsMessagingClient;
import com.pulse.statusagent.events.EventStream;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExcelImportControllerTest {
    private static final String USER_MATCH = """
            SELECT id FROM users
            WHERE role='EMPLOYEE' AND (lower(email)=lower(?) OR lower(display_name)=lower(?))
            """;

    @Test
    void mapsTrackerHeadersAndPreservesTrackerFieldsInPreview() throws Exception {
        JdbcTemplate jdbc = managerJdbc();
        ExcelImportController controller = new ExcelImportController(jdbc, mock(EventStream.class),
                mock(TeamsMessagingClient.class));
        HttpServletRequest request = managerRequest();
        MockMultipartFile file = workbook(List.of(
                "Tracker Number", "Task/CR Description", "Assigned to", "Task status",
                "Task Delivery date", "Target Delivery date", "Task progress", "Comments"),
                List.of("FBFM-122", "New Blog", "", "Move to UAT", "",
                        LocalDate.of(2026, 8, 12).toString(), "60%",
                        "30/11 Working on new blog\nWaiting for review"));

        Map<String, Object> preview = controller.preview(file, request);
        Map<?, ?> mapping = (Map<?, ?>) preview.get("mapping");
        Map<?, ?> row = (Map<?, ?>) ((List<?>) preview.get("rows")).getFirst();

        assertEquals("Tracker Number", mapping.get("taskKey"));
        assertEquals("Task/CR Description", mapping.get("title"));
        assertEquals("Target Delivery date", mapping.get("dueDate"));
        assertEquals("Task Delivery date", mapping.get("deliveryDate"));
        assertEquals("Task progress", mapping.get("progress"));
        assertEquals("Comments", mapping.get("trackerComments"));
        assertEquals("IN_PROGRESS", row.get("dashboardStatus"));
        assertEquals("60%", row.get("progress"));
        assertEquals("2026-08-12", row.get("dueDate"));
        assertTrue(((List<?>) row.get("errors")).isEmpty());

        when(jdbc.queryForList(
                eq("SELECT id,due_date,assignee_id FROM tasks WHERE lower(task_key)=lower(?)"),
                eq("FBFM-122"))).thenReturn(List.of());
        when(jdbc.queryForObject(
                eq("SELECT id FROM tasks WHERE lower(task_key)=lower(?)"),
                eq(Long.class), eq("FBFM-122"))).thenReturn(123L);
        Map<String, String> commitMapping = Map.of(
                "taskKey", "Tracker Number",
                "title", "Task/CR Description",
                "assignee", "Assigned to",
                "status", "Task status",
                "dueDate", "Target Delivery date",
                "deliveryDate", "Task Delivery date",
                "progress", "Task progress",
                "trackerComments", "Comments");
        Map<String, Object> commit = controller.commit(
                String.valueOf(preview.get("previewId")), commitMapping, request);
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("INSERT INTO tasks"), arguments.capture());

        assertEquals(1, commit.get("upserted"));
        assertEquals("Move to UAT", arguments.getValue()[11]);
        assertEquals("30/11 Working on new blog\nWaiting for review", arguments.getValue()[12]);
        assertEquals(60, arguments.getValue()[10]);
    }

    @Test
    void resolvesAllClearlyMatchedAssigneesOnOneTask() throws Exception {
        JdbcTemplate jdbc = managerJdbc();
        when(jdbc.query(eq(USER_MATCH), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(),
                eq("Naidu/Venkatesh M"), eq("Naidu/Venkatesh M"))).thenReturn(List.of());
        when(jdbc.query(eq(USER_MATCH), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(),
                eq("Naidu"), eq("Naidu"))).thenReturn(List.of(21L));
        when(jdbc.query(eq(USER_MATCH), org.mockito.ArgumentMatchers.<RowMapper<Long>>any(),
                eq("Venkatesh M"), eq("Venkatesh M"))).thenReturn(List.of(22L));
        TeamsMessagingClient teams = mock(TeamsMessagingClient.class);
        ExcelImportController controller = new ExcelImportController(jdbc, mock(EventStream.class), teams);
        MockMultipartFile file = workbook(
                List.of("Tracker Number", "Task/CR Description", "Assigned to", "Task status"),
                List.of("FBFM-122", "New Blog", "Naidu/Venkatesh M", "Move to UAT"));

        Map<String, Object> preview = controller.preview(file, managerRequest());
        Map<?, ?> row = (Map<?, ?>) ((List<?>) preview.get("rows")).getFirst();
        List<?> errors = (List<?>) row.get("errors");

        assertTrue(errors.isEmpty());
        assertEquals(List.of(21L, 22L), row.get("resolvedAssigneeIds"));

        when(jdbc.queryForList(
                eq("SELECT id,due_date,assignee_id FROM tasks WHERE lower(task_key)=lower(?)"),
                eq("FBFM-122"))).thenReturn(List.of());
        when(jdbc.queryForObject(
                eq("SELECT id FROM tasks WHERE lower(task_key)=lower(?)"),
                eq(Long.class), eq("FBFM-122"))).thenReturn(123L);
        Map<String, String> mapping = Map.of(
                "taskKey", "Tracker Number",
                "title", "Task/CR Description",
                "assignee", "Assigned to",
                "status", "Task status");
        Map<String, Object> commit = controller.commit(
                String.valueOf(preview.get("previewId")), mapping, managerRequest());

        assertEquals(1, commit.get("upserted"));
        verify(jdbc).update(contains("INSERT INTO task_assignees"), eq(123L), eq(21L), eq(1L));
        verify(jdbc).update(contains("INSERT INTO task_assignees"), eq(123L), eq(22L), eq(1L));
        verify(jdbc).update(contains("VALUES(?,?,'IN_APP',?)"), eq(21L), eq(123L),
                eq("New task imported from Excel: New Blog"));
        verify(jdbc).update(contains("VALUES(?,?,'IN_APP',?)"), eq(22L), eq(123L),
                eq("New task imported from Excel: New Blog"));
        verify(teams).sendTaskAssignmentNotifications(List.of(123L));
    }

    private JdbcTemplate managerJdbc() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(eq("SELECT role FROM users WHERE id=?"), eq(String.class), eq(1L)))
                .thenReturn("MANAGER");
        return jdbc;
    }

    private HttpServletRequest managerRequest() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("userId")).thenReturn(1L);
        return request;
    }

    private MockMultipartFile workbook(List<String> headers, List<String> values) throws Exception {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Tasks");
            var header = sheet.createRow(0);
            for (int i = 0; i < headers.size(); i++) header.createCell(i).setCellValue(headers.get(i));

            var row = sheet.createRow(1);
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("d-MMM"));
            for (int i = 0; i < values.size(); i++) {
                var cell = row.createCell(i);
                if (values.get(i).isBlank()) continue;
                if (headers.get(i).equals("Target Delivery date")) {
                    cell.setCellValue(Date.valueOf(values.get(i)));
                    cell.setCellStyle(dateStyle);
                } else {
                    cell.setCellValue(values.get(i));
                }
            }
            workbook.write(output);
            return new MockMultipartFile("file", "tracker.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", output.toByteArray());
        }
    }
}
