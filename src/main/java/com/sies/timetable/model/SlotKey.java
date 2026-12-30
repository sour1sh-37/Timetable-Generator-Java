package com.sies.timetable.model;

import java.util.Objects;

/**
 * Canonical slot coordinate key for protection maps and repair scopes.
 */
public record SlotKey(String classId, Day day, int period) {
    public SlotKey {
        Objects.requireNonNull(classId, "classId must not be null");
        Objects.requireNonNull(day, "day must not be null");
        classId = classId.trim().toUpperCase();
    }

    public static SlotKey of(SchoolClass sc, Day day, int period) {
        return new SlotKey(sc.getCanonicalName(), day, period);
    }

    public String toCompactString() {
        return classId + "|" + day.name() + "|P" + period;
    }
}
