package com.pulse.statusagent.task;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public final class ReminderShift {
    private ReminderShift() {}

    public static long days(LocalDate previousDueDate, LocalDate newDueDate) {
        if (previousDueDate == null || newDueDate == null) return 0;
        return ChronoUnit.DAYS.between(previousDueDate, newDueDate);
    }
}
