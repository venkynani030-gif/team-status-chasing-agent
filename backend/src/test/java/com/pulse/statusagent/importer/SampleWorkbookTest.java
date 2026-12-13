package com.pulse.statusagent.importer;

import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SampleWorkbookTest {
    @Test
    void sampleWorkbookIsReadableAndContainsTaskRows() throws Exception {
        Path projectRoot = Path.of(System.getProperty("user.dir"));
        Path workbookPath = Files.exists(projectRoot.resolve("sample-tasks.xlsx"))
                ? projectRoot.resolve("sample-tasks.xlsx")
                : projectRoot.resolve("../sample-tasks.xlsx").normalize();
        try (InputStream input = Files.newInputStream(workbookPath);
             var workbook = WorkbookFactory.create(input)) {
            DataFormatter formatter = new DataFormatter();
            var sheet = workbook.getSheetAt(0);

            assertEquals("Task ID", formatter.formatCellValue(sheet.getRow(0).getCell(0)));
            assertEquals("PULSE-DEMO-301", formatter.formatCellValue(sheet.getRow(1).getCell(0)));
            assertEquals(3, sheet.getLastRowNum());
        }
    }
}
