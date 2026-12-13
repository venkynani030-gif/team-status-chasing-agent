package com.pulse.statusagent.task;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReminderShiftTest {
    @Test
    void shiftsUpcomingRemindersByTheChangeInDueDays() {
        assertEquals(4, ReminderShift.days(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-14")));
        assertEquals(-2, ReminderShift.days(LocalDate.parse("2026-12-10"), LocalDate.parse("2026-12-08")));
        assertEquals(0, ReminderShift.days(null, LocalDate.parse("2026-12-10")));
    }
}
