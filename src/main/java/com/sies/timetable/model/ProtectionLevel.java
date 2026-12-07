package com.sies.timetable.model;

/**
 * Unified protection level controlling whether a timetable assignment
 * may be moved during adaptive conflict repair or manual editing.
 */
public enum ProtectionLevel {
    /** Assignment is strictly pinned and cannot be moved by manual edits or repair. */
    HARD_LOCK,
    /** Assignment may move during conflict repair only when necessary, incurring a high penalty. */
    PROTECTED,
    /** Default protection level: assignment may move when needed with standard disruption penalty. */
    FLEXIBLE;

    public static ProtectionLevel parseOrDefault(String raw, ProtectionLevel fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback != null ? fallback : FLEXIBLE;
        }
        String norm = raw.trim().toUpperCase().replace('-', '_').replace(' ', '_');
        return switch (norm) {
            case "HARD_LOCK", "HARDLOCK", "LOCKED", "LOCK" -> HARD_LOCK;
            case "PROTECTED", "SOFT_LOCK", "SOFTLOCK", "PROTECT" -> PROTECTED;
            case "FLEXIBLE", "UNLOCKED", "NORMAL", "DEFAULT" -> FLEXIBLE;
            default -> throw new IllegalArgumentException(
                    "Invalid protection level '" + raw + "'. Supported values: HARD_LOCK, PROTECTED, FLEXIBLE."
            );
        };
    }

    public String getDisplayLabel() {
        return switch (this) {
            case HARD_LOCK -> "Hard Lock";
            case PROTECTED -> "Protected";
            case FLEXIBLE -> "Flexible";
        };
    }
}
