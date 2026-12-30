package com.sies.timetable.validator;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.solver.SoftConstraintBuilder;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Independent post-solve validator that verifies the generated Schedule against all
 * Hard Constraints (H1–H11, plus S7 when HARD) and Soft Constraints (S1–S9) with granular,
 * location-specific diagnostic records and human-readable explanations.
 */
public class ScheduleValidator {

    public record StructuredViolationInfo(
            List<String> classIds,
            List<String> classLabels,
            List<String> subjectLabels,
            List<String> teacherCodes,
            List<String> days,
            List<Integer> periods
    ) {
        public StructuredViolationInfo {
            classIds = classIds != null ? List.copyOf(classIds) : List.of();
            classLabels = classLabels != null ? List.copyOf(classLabels) : List.of();
            subjectLabels = subjectLabels != null ? List.copyOf(subjectLabels) : List.of();
            teacherCodes = teacherCodes != null ? List.copyOf(teacherCodes) : List.of();
            days = days != null ? List.copyOf(days) : List.of();
            periods = periods != null ? List.copyOf(periods) : List.of();
        }
    }

    public record ViolationDetail(
            String constraintId,
            String constraintName,
            String severity, // HARD or SOFT
            String day,
            String period,
            String className,
            String teacher,
            String subject,
            String resource,
            String conflictingAssignments,
            String reason,
            int penaltyScore,
            StructuredViolationInfo structured
    ) {
        public ViolationDetail(
                String constraintId,
                String constraintName,
                String severity,
                String day,
                String period,
                String className,
                String teacher,
                String subject,
                String resource,
                String conflictingAssignments,
                String reason,
                int penaltyScore
        ) {
            this(constraintId, constraintName, severity, day, period, className, teacher, subject,
                    resource, conflictingAssignments, reason, penaltyScore, null);
        }

        public String getFormattedSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(constraintId).append("] ").append(constraintName)
                    .append(" (").append(severity).append(")\n");
            if (day != null && !day.isEmpty() || (period != null && !period.isEmpty())) {
                sb.append("  • Time: ").append(day != null ? day : "");
                if (period != null && !period.isEmpty()) sb.append(" • Period ").append(period);
                sb.append("\n");
            }
            if (className != null && !className.isEmpty()) sb.append("  • Class: ").append(className).append("\n");
            if (teacher != null && !teacher.isEmpty()) sb.append("  • Teacher: ").append(teacher).append("\n");
            if (subject != null && !subject.isEmpty()) sb.append("  • Subject: ").append(subject).append("\n");
            if (resource != null && !resource.isEmpty()) sb.append("  • Resource: ").append(resource).append("\n");
            if (conflictingAssignments != null && !conflictingAssignments.isEmpty()) {
                sb.append("  • Conflicts: ").append(conflictingAssignments).append("\n");
            }
            sb.append("  • Reason: ").append(reason);
            return sb.toString();
        }
    }

    public record ConstraintCheck(
            String constraintId,
            String name,
            String type, // HARD or SOFT
            String status, // PASS, FAIL, OPTIMIZED, NOT_EVALUATED, DISABLED
            int violationCount,
            int penaltyScore,
            String details,
            String implementationStatus, // IMPLEMENTED_AND_EVALUATED, NOT_IMPLEMENTED, DISABLED
            boolean activeInSolver,
            String definitionNote
    ) {
        public ConstraintCheck(String constraintId, String name, String type, String status,
                               int violationCount, int penaltyScore, String details) {
            this(
                    constraintId,
                    name,
                    type,
                    status,
                    violationCount,
                    penaltyScore,
                    details,
                    defaultImplStatus(status),
                    "PASS".equals(status) || "FAIL".equals(status) || "OPTIMIZED".equals(status),
                    null
            );
        }

        private static String defaultImplStatus(String status) {
            if ("DISABLED".equalsIgnoreCase(status)) return "DISABLED";
            if ("NOT_EVALUATED".equalsIgnoreCase(status)) return "NOT_IMPLEMENTED";
            return "IMPLEMENTED_AND_EVALUATED";
        }
    }

    public record ScheduleValidationResult(
            boolean allHardConstraintsPassed,
            int totalHardViolations,
            int totalSoftPenalty,
            List<ConstraintCheck> checks,
            List<ViolationDetail> violations
    ) {
        public List<ViolationDetail> getHardViolations() {
            return violations.stream().filter(v -> "HARD".equalsIgnoreCase(v.severity())).toList();
        }

        public List<ViolationDetail> getSoftViolations() {
            return violations.stream().filter(v -> "SOFT".equalsIgnoreCase(v.severity())).toList();
        }
    }

    public static ScheduleValidationResult validate(
            Schedule schedule,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<ConstraintSpec> constraintSpecs
    ) {
        List<ConstraintCheck> checks = new ArrayList<>();
        List<ViolationDetail> violations = new ArrayList<>();
        int totalHardViolations = 0;
        int totalSoftPenalty = 0;

        int numClasses = recResult.classes().size();
        int numDays = config.getDays().size();
        int numPeriods = config.getPeriodsPerDay();
        int recessAfter = config.getRecessAfterPeriod();

        // -------------------------------------------------------------
        // H3: Class Slot Capacity & Allotment Coverage (includes mandatory H13 synchronized activities)
        // -------------------------------------------------------------
        int h3Violations = 0;
        int totalSyncSchoolPeriods = 0;
        for (SchoolClass sc : recResult.classes()) {
            totalSyncSchoolPeriods += config.getTotalSynchronizedPeriodsForClass(sc);
        }
        int totalExpectedSchoolPeriods = recResult.allocations().stream().mapToInt(TeachingAllocation::getPeriodCount).sum()
                + totalSyncSchoolPeriods;

        // Detect raw overlapping assignments for the same (class, day, period) directly from list
        Map<String, List<ScheduleAssignment>> rawClassSlotAssignments = new LinkedHashMap<>();
        for (ScheduleAssignment sa : schedule.getAssignments()) {
            String key = sa.schoolClass().getCanonicalName() + "|" + sa.getDay().name() + "|" + sa.getPeriodIndex();
            rawClassSlotAssignments.computeIfAbsent(key, k -> new ArrayList<>()).add(sa);
        }
        for (List<ScheduleAssignment> slotList : rawClassSlotAssignments.values()) {
            if (slotList.size() > 1) {
                ScheduleAssignment first = slotList.get(0);
                h3Violations++;
                String overlapDesc = slotList.stream()
                        .map(a -> a.subject().getNormalizedName() + (a.isSynchronizedActivity() ? " [SYNC]" : " (" + a.teacher().getCode() + ")"))
                        .collect(Collectors.joining(" vs "));
                violations.add(new ViolationDetail(
                        "H3", "Overlapping Class Time Slot", "HARD",
                        first.getDay().getDisplayName(), String.valueOf(first.getPeriodIndex()),
                        first.schoolClass().getDisplayName(),
                        slotList.stream().map(a -> a.teacher().getCode()).distinct().collect(Collectors.joining(", ")),
                        slotList.stream().map(a -> a.subject().getNormalizedName()).distinct().collect(Collectors.joining(", ")),
                        "",
                        overlapDesc,
                        String.format("Class %s has %d overlapping assignments at %s Period %d: %s.",
                                first.schoolClass().getDisplayName(), slotList.size(),
                                first.getDay().getDisplayName(), first.getPeriodIndex(), overlapDesc),
                        0,
                        new StructuredViolationInfo(
                                List.of(first.schoolClass().getCanonicalName()),
                                List.of(first.schoolClass().getDisplayName()),
                                slotList.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                slotList.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                List.of(first.getDay().getDisplayName()),
                                List.of(first.getPeriodIndex())
                        )
                ));
            }
        }

        for (SchoolClass sc : recResult.classes()) {
            int classExpectedPeriods = recResult.allocations().stream()
                    .filter(a -> a.getSchoolClass().equals(sc))
                    .mapToInt(TeachingAllocation::getPeriodCount)
                    .sum() + config.getTotalSynchronizedPeriodsForClass(sc);
            int classScheduledPeriods = schedule.getAssignmentsForClass(sc).size();

            if (classScheduledPeriods != classExpectedPeriods) {
                h3Violations++;
                violations.add(new ViolationDetail(
                        "H3", "Class Scheduled Count Mismatch", "HARD",
                        "All Days", "All Periods", sc.getDisplayName(), "", "", "",
                        String.format("Scheduled: %d | Expected: %d", classScheduledPeriods, classExpectedPeriods),
                        String.format("Class %s has %d scheduled periods, but requires %d.", sc.getDisplayName(), classScheduledPeriods, classExpectedPeriods),
                        0,
                        new StructuredViolationInfo(
                                List.of(sc.getCanonicalName()),
                                List.of(sc.getDisplayName()),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of()
                        )
                ));
            }

            for (Day d : config.getDays()) {
                int numPeriodsForDay = config.getDailyPeriods(d);
                for (int p = 1; p <= numPeriodsForDay; p++) {
                    Period period = config.getPeriods().get(p);
                    ScheduleAssignment sa = schedule.getAssignment(sc, d, period);
                    if (sa == null && classExpectedPeriods >= config.getTotalWeeklyPeriods()) {
                        h3Violations++;
                        violations.add(new ViolationDetail(
                                "H3", "Unfilled Class Time Slot", "HARD",
                                d.getDisplayName(), String.valueOf(p), sc.getDisplayName(), "", "", "",
                                "Slot is EMPTY",
                                "Every class must have exactly one subject/teacher assigned to every instructional time slot when operating at full capacity.",
                                0,
                                new StructuredViolationInfo(
                                        List.of(sc.getCanonicalName()),
                                        List.of(sc.getDisplayName()),
                                        List.of(),
                                        List.of(),
                                        List.of(d.getDisplayName()),
                                        List.of(p)
                                )
                        ));
                    }
                }
            }
        }
        if (schedule.getTotalAssignmentsCount() != totalExpectedSchoolPeriods) {
            h3Violations++;
            violations.add(new ViolationDetail(
                    "H3", "Total Scheduled Slots Mismatch", "HARD",
                    "All Days", "All Periods", "All Classes", "", "", "",
                    String.format("Scheduled count: %d / %d slots", schedule.getTotalAssignmentsCount(), totalExpectedSchoolPeriods),
                    String.format("Total scheduled school slots must equal exactly %d.", totalExpectedSchoolPeriods),
                    0,
                    new StructuredViolationInfo(List.of(), List.of(), List.of(), List.of(), List.of(), List.of())
            ));
        }
        checks.add(new ConstraintCheck("H3", "Single Assignment Per Class Slot", "HARD",
                h3Violations == 0 ? "PASS" : "FAIL", h3Violations, 0,
                h3Violations == 0 ? String.format("All %d required class time slots are uniquely filled.", totalExpectedSchoolPeriods) : h3Violations + " slot violations."));
        totalHardViolations += h3Violations;

        // -------------------------------------------------------------
        // H9: Exact Granular Allotment Fulfillment (393 atomic matches)
        // -------------------------------------------------------------
        int h9Violations = 0;
        Map<TeachingAllocation, Long> scheduledCountsByAlloc = new HashMap<>();
        Set<TeachingAllocation> expectedAllocs = new HashSet<>(recResult.allocations());
        List<ScheduleAssignment> unlinkedAssignments = new ArrayList<>();
        for (ScheduleAssignment sa : schedule.getAssignments()) {
            if (sa.isSynchronizedActivity() && sa.allocation() == null) {
                // Standalone unlinked H13 activity validated independently under H13
                continue;
            }
            TeachingAllocation saAlloc = sa.allocation();
            if (saAlloc == null || !expectedAllocs.contains(saAlloc)) {
                unlinkedAssignments.add(sa);
            } else {
                scheduledCountsByAlloc.merge(saAlloc, 1L, Long::sum);
            }
        }

        for (TeachingAllocation alloc : recResult.allocations()) {
            long scheduledCount = scheduledCountsByAlloc.getOrDefault(alloc, 0L);

            if (scheduledCount != alloc.getPeriodCount()) {
                h9Violations++;
                String diffText = (scheduledCount < alloc.getPeriodCount()) ?
                        "Missing: " + (alloc.getPeriodCount() - scheduledCount) :
                        "Excess: " + (scheduledCount - alloc.getPeriodCount());

                violations.add(new ViolationDetail(
                        "H9", "Incorrect Allotment Count", "HARD",
                        "Weekly Allotment", "N/A", alloc.getSchoolClass().getDisplayName(),
                        alloc.getTeacher().getFullName() + " (" + alloc.getTeacher().getCode() + ")",
                        alloc.getSubject().getNormalizedName(), "",
                        String.format("Required: %d | Scheduled: %d | %s", alloc.getPeriodCount(), scheduledCount, diffText),
                        String.format("Every atomic requirement must exactly fulfill its allocated periods (Required: %d, Actual: %d).",
                                alloc.getPeriodCount(), scheduledCount),
                        0,
                        new StructuredViolationInfo(
                                List.of(alloc.getSchoolClass().getCanonicalName()),
                                List.of(alloc.getSchoolClass().getDisplayName()),
                                List.of(alloc.getSubject().getNormalizedName()),
                                List.of(alloc.getTeacher().getCode()),
                                List.of(),
                                List.of()
                        )
                ));
            }
        }

        for (ScheduleAssignment sa : unlinkedAssignments) {
            h9Violations++;
            String allocDesc = sa.allocation() == null ? "Missing TeachingAllocation reference" : "Unknown TeachingAllocation ID " + sa.allocation().getId();
            violations.add(new ViolationDetail(
                    "H9", "Unlinked Assignment Allotment", "HARD",
                    sa.getDay().getDisplayName(), String.valueOf(sa.getPeriodIndex()),
                    sa.schoolClass().getDisplayName(),
                    sa.teacher().getFullName() + " (" + sa.teacher().getCode() + ")",
                    sa.subject().getNormalizedName(), "",
                    allocDesc,
                    "Scheduled assignment is incomplete or does not reference an approved teaching allocation.",
                    0,
                    new StructuredViolationInfo(
                            List.of(sa.schoolClass().getCanonicalName()),
                            List.of(sa.schoolClass().getDisplayName()),
                            List.of(sa.subject().getNormalizedName()),
                            List.of(sa.teacher().getCode()),
                            List.of(sa.getDay().getDisplayName()),
                            List.of(sa.getPeriodIndex())
                    )
            ));
        }
        checks.add(new ConstraintCheck("H9", "Exact Granular Allotment Fulfillment", "HARD",
                h9Violations == 0 ? "PASS" : "FAIL", h9Violations, 0,
                h9Violations == 0 ? "All atomic requirement period counts exactly matched." : h9Violations + " allotment mismatches."));
        totalHardViolations += h9Violations;

        // -------------------------------------------------------------
        // H4: Single Class Per Teacher Slot (Teacher Clash)
        // -------------------------------------------------------------
        int h4Violations = 0;
        for (Teacher t : recResult.teachers()) {
            for (Day d : config.getDays()) {
                int numPeriodsForDay = config.getDailyPeriods(d);
                for (int p = 1; p <= numPeriodsForDay; p++) {
                    Period period = config.getPeriods().get(p);
                    TimeSlot slot = new TimeSlot(d, period);
                    List<ScheduleAssignment> tAssigns = schedule.getAssignmentsAtSlot(slot).stream()
                            .filter(a -> a.teacher().equals(t))
                            .toList();

                    // Multiple divisions attending the SAME synchronized activity count as 1 combined session.
                    // Regular+regular, regular+sync, or two different sync activities count as a teacher clash.
                    int distinctSessions = 0;
                    Set<String> seenSyncIds = new HashSet<>();
                    for (ScheduleAssignment sa : tAssigns) {
                        if (sa.isSynchronizedActivity()) {
                            if (seenSyncIds.add(sa.synchronizedActivityId())) {
                                distinctSessions++;
                            }
                        } else {
                            distinctSessions++;
                        }
                    }

                    if (distinctSessions > 1) {
                        h4Violations++;
                        String conflictClasses = tAssigns.stream()
                                .map(a -> a.schoolClass().getDisplayName() + " (" + a.subject().getNormalizedName()
                                        + (a.isSynchronizedActivity() ? " [SYNC]" : "") + ")")
                                .collect(Collectors.joining(" vs "));

                        violations.add(new ViolationDetail(
                                "H4", "Teacher Clash", "HARD",
                                d.getDisplayName(), String.valueOf(p),
                                tAssigns.stream().map(a -> a.schoolClass().getDisplayName()).collect(Collectors.joining(", ")),
                                t.getFullName() + " (" + t.getCode() + ")",
                                tAssigns.stream().map(a -> a.subject().getNormalizedName()).collect(Collectors.joining(", ")),
                                "",
                                conflictClasses,
                                "The same teacher is assigned to multiple classes during the same time slot.",
                                0,
                                new StructuredViolationInfo(
                                        tAssigns.stream().map(a -> a.schoolClass().getCanonicalName()).distinct().toList(),
                                        tAssigns.stream().map(a -> a.schoolClass().getDisplayName()).distinct().toList(),
                                        tAssigns.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                        List.of(t.getCode()),
                                        List.of(d.getDisplayName()),
                                        List.of(p)
                                )
                        ));
                    }
                }
            }
        }
        checks.add(new ConstraintCheck("H4", "Single Class Per Teacher Slot", "HARD",
                h4Violations == 0 ? "PASS" : "FAIL", h4Violations, 0,
                h4Violations == 0 ? "Zero teacher double-booking clashes." : h4Violations + " teacher clashes."));
        totalHardViolations += h4Violations;

        // -------------------------------------------------------------
        // H1: Class Teacher First Period Allocation
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H1")) {
            checks.add(new ConstraintCheck("H1", "Class Teacher First Period Allocation", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h1Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
                if (ctm != null && ctm.getClassTeacher() != null) {
                    Teacher ct = ctm.getClassTeacher();
                    int totalCtAllocInClass = recResult.allocations().stream()
                            .filter(a -> a.getSchoolClass().equals(sc) && a.getTeacher().equals(ct))
                            .mapToInt(TeachingAllocation::getPeriodCount)
                            .sum();

                    if (totalCtAllocInClass > 0) {
                        int activeDaysWithP1 = 0;
                        for (Day d : config.getDays()) {
                            if (config.getDailyPeriods(d) > 0) activeDaysWithP1++;
                        }
                        int expectedP1 = Math.min(activeDaysWithP1, totalCtAllocInClass);
                        long actualP1 = schedule.getAssignmentsForClass(sc).stream()
                                .filter(a -> !a.isSynchronizedActivity() && a.isPeriod1() && a.teacher().equals(ct))
                                .count();

                        if (actualP1 != expectedP1) {
                            h1Violations++;
                            violations.add(new ViolationDetail(
                                    "H1", "Class Teacher Period 1 Mismatch", "HARD",
                                    "Weekly Schedule", "Period 1", sc.getDisplayName(),
                                    ct.getFullName() + " (" + ct.getCode() + ")",
                                    "Allocated Subjects in Class", "",
                                    String.format("Expected Period 1s: %d | Actual: %d", expectedP1, actualP1),
                                    String.format("Class teacher %s for %s must teach in Period 1 on %d days (actual: %d).",
                                            ct.getCode(), sc.getDisplayName(), expectedP1, actualP1),
                                    0,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            List.of(),
                                            List.of(ct.getCode()),
                                            List.of(),
                                            List.of(1)
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("H1", "Class Teacher First Period Allocation", "HARD",
                    h1Violations == 0 ? "PASS" : "FAIL", h1Violations, 0,
                    h1Violations == 0 ? "Class teacher Period 1 allocations are fulfilled to maximum capacity." : h1Violations + " Period 1 allocation mismatches."));
            totalHardViolations += h1Violations;
        }

        // -------------------------------------------------------------
        // H2: Max Continuous Lectures Per Teacher
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H2")) {
            checks.add(new ConstraintCheck("H2", "Max Continuous Lectures Per Teacher", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h2Violations = 0;
            int baseMax = config.getH2MaxContinuousLectures();
            for (Teacher t : recResult.teachers()) {
                int maxCont = (t.getTotalWorkload() <= 30) ? baseMax : Math.max(baseMax, baseMax + 1);

                for (Day d : config.getDays()) {
                    int numPeriodsForDay = config.getDailyPeriods(d);
                    boolean hasRecess = config.isRecessEnabled(d);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;

                    if (hasRecess && recessP > 0 && recessP < numPeriodsForDay) {
                        // Session 1: 1 .. recessP
                        h2Violations += checkConsecutiveSession(t, d, 1, recessP, maxCont, schedule, config, violations);

                        // Session 2: recessP + 1 .. numPeriodsForDay
                        h2Violations += checkConsecutiveSession(t, d, recessP + 1, numPeriodsForDay, maxCont, schedule, config, violations);
                    } else {
                        // Single continuous session for entire day without recess
                        h2Violations += checkConsecutiveSession(t, d, 1, numPeriodsForDay, maxCont, schedule, config, violations);
                    }
                }
            }
            checks.add(new ConstraintCheck("H2", "Max Continuous Lectures Per Teacher", "HARD",
                    h2Violations == 0 ? "PASS" : "FAIL", h2Violations, 0,
                    h2Violations == 0 ? "All teachers strictly adhere to continuous period limits per session." : h2Violations + " continuous lecture violations."));
            totalHardViolations += h2Violations;
        }

        // -------------------------------------------------------------
        // H5: Computer Lab Exclusivity
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H5")) {
            checks.add(new ConstraintCheck("H5", "Computer Lab Exclusivity", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h5Violations = 0;
            int maxLab = config.getH5MaxConcurrentLabClasses();
            for (Day d : config.getDays()) {
                int numPeriodsForDay = config.getDailyPeriods(d);
                for (int p = 1; p <= numPeriodsForDay; p++) {
                    Period period = config.getPeriods().get(p);
                    TimeSlot slot = new TimeSlot(d, period);
                    List<ScheduleAssignment> compAssigns = schedule.getAssignmentsAtSlot(slot).stream()
                            .filter(a -> !a.isSynchronizedActivity() && a.isComputer())
                            .toList();

                    if (compAssigns.size() > maxLab) {
                        h5Violations++;
                        String conflictClasses = compAssigns.stream()
                                .map(a -> a.schoolClass().getDisplayName() + " (" + a.teacher().getCode() + ")")
                                .collect(Collectors.joining(" vs "));

                        violations.add(new ViolationDetail(
                                "H5", "Computer Lab Conflict", "HARD",
                                d.getDisplayName(), String.valueOf(p),
                                compAssigns.stream().map(a -> a.schoolClass().getDisplayName()).collect(Collectors.joining(", ")),
                                compAssigns.stream().map(a -> a.teacher().getCode()).collect(Collectors.joining(", ")),
                                "Computer",
                                "Computer Lab",
                                conflictClasses,
                                String.format("More than %d classes (%d) are utilizing the computer lab simultaneously.", maxLab, compAssigns.size()),
                                0,
                                new StructuredViolationInfo(
                                        compAssigns.stream().map(a -> a.schoolClass().getCanonicalName()).distinct().toList(),
                                        compAssigns.stream().map(a -> a.schoolClass().getDisplayName()).distinct().toList(),
                                        compAssigns.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                        compAssigns.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                        List.of(d.getDisplayName()),
                                        List.of(p)
                                )
                        ));
                    }
                }
            }
            checks.add(new ConstraintCheck("H5", "Computer Lab Exclusivity", "HARD",
                    h5Violations == 0 ? "PASS" : "FAIL", h5Violations, 0,
                    h5Violations == 0 ? "Zero Computer Lab resource conflicts." : h5Violations + " lab conflicts."));
            totalHardViolations += h5Violations;
        }

        // -------------------------------------------------------------
        // H6: PE Prohibitions in Period
        // -------------------------------------------------------------
        int prohibitedP = config.getH6ProhibitedPeriod();
        if (!config.isHardConstraintEnabled("H6")) {
            checks.add(new ConstraintCheck("H6", "Physical Education Prohibited in Period " + prohibitedP, "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h6Violations = 0;
            for (ScheduleAssignment sa : schedule.getAssignments()) {
                if (!sa.isSynchronizedActivity() && sa.isPhysicalEducation() && sa.getPeriodIndex() == prohibitedP) {
                    h6Violations++;
                    violations.add(new ViolationDetail(
                            "H6", "P.E. in Period " + prohibitedP, "HARD",
                            sa.getDay().getDisplayName(), String.valueOf(prohibitedP), sa.schoolClass().getDisplayName(),
                            sa.teacher().getFullName() + " (" + sa.teacher().getCode() + ")",
                            "Physical Education", "School Ground",
                            sa.schoolClass().getDisplayName() + " → P.E. (Period " + prohibitedP + ")",
                            "Physical Education is strictly prohibited in Period " + prohibitedP + " (reserved for morning opening/assembly).",
                            0,
                            new StructuredViolationInfo(
                                    List.of(sa.schoolClass().getCanonicalName()),
                                    List.of(sa.schoolClass().getDisplayName()),
                                    List.of(sa.subject().getNormalizedName()),
                                    List.of(sa.teacher().getCode()),
                                    List.of(sa.getDay().getDisplayName()),
                                    List.of(prohibitedP)
                            )
                    ));
                }
            }
            checks.add(new ConstraintCheck("H6", "Physical Education Prohibited in Period " + prohibitedP, "HARD",
                    h6Violations == 0 ? "PASS" : "FAIL", h6Violations, 0,
                    h6Violations == 0 ? "No P.E. lectures in Period " + prohibitedP + "." : h6Violations + " Period " + prohibitedP + " P.E. violations."));
            totalHardViolations += h6Violations;
        }

        // -------------------------------------------------------------
        // H7: PE Prohibitions Immediately After Recess
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H7")) {
            checks.add(new ConstraintCheck("H7", "Physical Education Prohibited Immediately After Recess", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h7Violations = 0;
            for (ScheduleAssignment sa : schedule.getAssignments()) {
                if (!sa.isSynchronizedActivity() && sa.isPhysicalEducation()) {
                    if (config.isRecessEnabled(sa.getDay())) {
                        int recessP = config.getRecessAfterPeriod(sa.getDay());
                        if (recessP > 0 && sa.getPeriodIndex() == recessP + 1) {
                            h7Violations++;
                            violations.add(new ViolationDetail(
                                    "H7", "P.E. Immediately After Recess", "HARD",
                                    sa.getDay().getDisplayName(), String.valueOf(recessP + 1), sa.schoolClass().getDisplayName(),
                                    sa.teacher().getFullName() + " (" + sa.teacher().getCode() + ")",
                                    "Physical Education", "School Ground",
                                    sa.schoolClass().getDisplayName() + " → P.E. (After Recess)",
                                    "Physical Education is strictly prohibited immediately following recess.",
                                    0,
                                    new StructuredViolationInfo(
                                            List.of(sa.schoolClass().getCanonicalName()),
                                            List.of(sa.schoolClass().getDisplayName()),
                                            List.of(sa.subject().getNormalizedName()),
                                            List.of(sa.teacher().getCode()),
                                            List.of(sa.getDay().getDisplayName()),
                                            List.of(recessP + 1)
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("H7", "Physical Education Prohibited Immediately After Recess", "HARD",
                    h7Violations == 0 ? "PASS" : "FAIL", h7Violations, 0,
                    h7Violations == 0 ? "No P.E. lectures immediately after recess." : h7Violations + " after-recess P.E. violations."));
            totalHardViolations += h7Violations;
        }

        // -------------------------------------------------------------
        // H8: Max Activity Periods Per Day
        // -------------------------------------------------------------
        int maxAct = config.getH8MaxActivityPeriodsPerDay();
        if (!config.isHardConstraintEnabled("H8")) {
            checks.add(new ConstraintCheck("H8", "Max " + maxAct + " Activity Periods Per Class Per Day", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h8Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (Day d : config.getDays()) {
                    List<ScheduleAssignment> actAssigns = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                            .filter(a -> !a.isSynchronizedActivity() && a.isActivity())
                            .toList();

                    if (actAssigns.size() > maxAct) {
                        h8Violations++;
                        String actList = actAssigns.stream()
                                .map(a -> "P" + a.getPeriodIndex() + " → " + a.subject().getNormalizedName() + " (" + a.teacher().getCode() + ")")
                                .collect(Collectors.joining(", "));

                        violations.add(new ViolationDetail(
                                "H8", "Excessive Activity Periods", "HARD",
                                d.getDisplayName(), actAssigns.stream().map(a -> "P" + a.getPeriodIndex()).collect(Collectors.joining(", ")),
                                sc.getDisplayName(),
                                actAssigns.stream().map(a -> a.teacher().getCode()).collect(Collectors.joining(", ")),
                                actAssigns.stream().map(a -> a.subject().getNormalizedName()).collect(Collectors.joining(", ")),
                                "",
                                actList + " [Total: " + actAssigns.size() + "]",
                                String.format("Class has %d activity periods on %s, exceeding the maximum allowed limit of %d per day.",
                                        actAssigns.size(), d.getDisplayName(), maxAct),
                                0,
                                new StructuredViolationInfo(
                                        List.of(sc.getCanonicalName()),
                                        List.of(sc.getDisplayName()),
                                        actAssigns.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                        actAssigns.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                        List.of(d.getDisplayName()),
                                        actAssigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                )
                        ));
                    }
                }
            }
            checks.add(new ConstraintCheck("H8", "Max " + maxAct + " Activity Periods Per Class Per Day", "HARD",
                    h8Violations == 0 ? "PASS" : "FAIL", h8Violations, 0,
                    h8Violations == 0 ? "All classes satisfy max " + maxAct + " activity periods daily." : h8Violations + " activity limit violations."));
            totalHardViolations += h8Violations;
        }

        // -------------------------------------------------------------
        // H10: P.E. & Computer Same-Day Partition Around Recess
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H10")) {
            checks.add(new ConstraintCheck("H10", "P.E. and Computer Same-Day Partition", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h10Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (Day d : config.getDays()) {
                    List<ScheduleAssignment> dayAssigns = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                            .filter(a -> !a.isSynchronizedActivity())
                            .toList();
                    boolean hasPE = dayAssigns.stream().anyMatch(ScheduleAssignment::isPhysicalEducation);
                    boolean hasComp = dayAssigns.stream().anyMatch(ScheduleAssignment::isComputer);

                    if (hasPE && hasComp) {
                        boolean hasRecess = config.isRecessEnabled(d);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;

                        if (hasRecess && recessP > 0) {
                            boolean pePre = dayAssigns.stream().anyMatch(a -> a.isPhysicalEducation() && a.getPeriodIndex() <= recessP);
                            boolean pePost = dayAssigns.stream().anyMatch(a -> a.isPhysicalEducation() && a.getPeriodIndex() > recessP);
                            boolean compPre = dayAssigns.stream().anyMatch(a -> a.isComputer() && a.getPeriodIndex() <= recessP);
                            boolean compPost = dayAssigns.stream().anyMatch(a -> a.isComputer() && a.getPeriodIndex() > recessP);

                            boolean validSplit = (pePre && compPost) || (compPre && pePost);
                            if (!validSplit) {
                                h10Violations++;
                                ScheduleAssignment peAssign = dayAssigns.stream().filter(ScheduleAssignment::isPhysicalEducation).findFirst().orElse(null);
                                ScheduleAssignment compAssign = dayAssigns.stream().filter(ScheduleAssignment::isComputer).findFirst().orElse(null);
                                String locText = String.format("P.E. at Period %s, Computer at Period %s (both %s)",
                                        (peAssign != null ? peAssign.getPeriodIndex() : "?"),
                                        (compAssign != null ? compAssign.getPeriodIndex() : "?"),
                                        (pePre ? "Pre-Recess" : "Post-Recess"));

                                violations.add(new ViolationDetail(
                                        "H10", "P.E. and Computer Recess Partition Violation", "HARD",
                                        d.getDisplayName(),
                                        (peAssign != null ? "P" + peAssign.getPeriodIndex() : "") + ", " + (compAssign != null ? "P" + compAssign.getPeriodIndex() : ""),
                                        sc.getDisplayName(),
                                        (peAssign != null ? peAssign.teacher().getCode() : "") + ", " + (compAssign != null ? compAssign.teacher().getCode() : ""),
                                        "Physical Education & Computer",
                                        "Computer Lab / Ground",
                                        locText,
                                        "When P.E. and Computer occur on the same day, they must be separated across the recess boundary (one pre-recess, one post-recess).",
                                        0,
                                        new StructuredViolationInfo(
                                                List.of(sc.getCanonicalName()),
                                                List.of(sc.getDisplayName()),
                                                java.util.stream.Stream.of(peAssign, compAssign).filter(Objects::nonNull).map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                                java.util.stream.Stream.of(peAssign, compAssign).filter(Objects::nonNull).map(a -> a.teacher().getCode()).distinct().toList(),
                                                List.of(d.getDisplayName()),
                                                java.util.stream.Stream.of(peAssign, compAssign).filter(Objects::nonNull).map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                        )
                                ));
                            }
                        } else {
                            // Without recess, cannot partition PE and Computer across recess
                            h10Violations++;
                            violations.add(new ViolationDetail(
                                    "H10", "P.E. and Computer on Non-Recess Day", "HARD",
                                    d.getDisplayName(), "-", sc.getDisplayName(), "-",
                                    "Physical Education & Computer", "Computer Lab / Ground",
                                    "Both P.E. and Computer scheduled on a day without recess",
                                    "P.E. and Computer cannot be partitioned across recess on a day without a recess break.",
                                    0,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            dayAssigns.stream().filter(a -> a.isPhysicalEducation() || a.isComputer()).map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                            dayAssigns.stream().filter(a -> a.isPhysicalEducation() || a.isComputer()).map(a -> a.teacher().getCode()).distinct().toList(),
                                            List.of(d.getDisplayName()),
                                            dayAssigns.stream().filter(a -> a.isPhysicalEducation() || a.isComputer()).map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("H10", "P.E. and Computer Same-Day Partition", "HARD",
                    h10Violations == 0 ? "PASS" : "FAIL", h10Violations, 0,
                    h10Violations == 0 ? "All same-day P.E. and Computer sessions are cleanly split across recess." : h10Violations + " recess split violations."));
            totalHardViolations += h10Violations;
        }

        // -------------------------------------------------------------
        // H11: Separate Repeated Daily Regular Subject Lectures Using Recess
        // Practical/lab subjects are exempt.
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H11")) {
            checks.add(new ConstraintCheck("H11", "Repeated Daily Lectures Separated by Recess", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h11Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (Day d : config.getDays()) {
                    boolean hasRecess = config.isRecessEnabled(d);
                    int pDay = config.getDailyPeriods(d);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
                    Map<String, List<ScheduleAssignment>> bySubj = new LinkedHashMap<>();
                    for (ScheduleAssignment sa : schedule.getAssignmentsForClassAndDay(sc, d)) {
                        if (sa.isSynchronizedActivity() || config.isPracticalOrLab(sa.subject())) continue;
                        String key = sa.subject().getNormalizedName().toUpperCase().trim();
                        bySubj.computeIfAbsent(key, k -> new ArrayList<>()).add(sa);
                    }
                    for (Map.Entry<String, List<ScheduleAssignment>> e : bySubj.entrySet()) {
                        List<ScheduleAssignment> list = e.getValue();
                        if (list.size() <= 1) continue;
                        list.sort(Comparator.comparingInt(ScheduleAssignment::getPeriodIndex));
                        String subjLabel = list.get(0).subject().getNormalizedName();
                        String teachersLabel = list.stream().map(a -> a.teacher().getCode()).distinct().collect(Collectors.joining(", "));
                        List<Integer> periodsList = list.stream().map(ScheduleAssignment::getPeriodIndex).toList();
                        if (hasRecess && recessP > 0 && recessP < pDay) {
                            long pre = list.stream().filter(a -> a.getPeriodIndex() <= recessP).count();
                            long post = list.stream().filter(a -> a.getPeriodIndex() > recessP).count();
                            if (pre > 1 || post > 1) {
                                h11Violations++;
                                String reason = String.format(
                                        "%s appears %d times on %s (pre-recess: %d, post-recess: %d around Period %d recess). Repeated daily regular lectures must be split with at most 1 before and 1 after recess.",
                                        subjLabel, list.size(), d.getDisplayName(), pre, post, recessP);
                                violations.add(new ViolationDetail(
                                        "H11", "Repeated Subject Not Separated by Recess", "HARD",
                                        d.getDisplayName(),
                                        periodsList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")),
                                        sc.getDisplayName(), teachersLabel, subjLabel, "Recess after P" + recessP,
                                        String.format("%s at %s on %s", subjLabel, periodsList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")), d.getDisplayName()),
                                        reason, 0,
                                        new StructuredViolationInfo(
                                                List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                                List.of(subjLabel),
                                                list.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                                List.of(d.getDisplayName()), periodsList
                                        )
                                ));
                            }
                        } else {
                            h11Violations++;
                            String reason = String.format(
                                    "%s appears %d times on %s, which has no recess break to separate repeated daily lectures.",
                                    subjLabel, list.size(), d.getDisplayName());
                            violations.add(new ViolationDetail(
                                    "H11", "Repeated Subject on Non-Recess Day", "HARD",
                                    d.getDisplayName(),
                                    periodsList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")),
                                    sc.getDisplayName(), teachersLabel, subjLabel, "No Recess",
                                    String.format("%s at %s on %s", subjLabel, periodsList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")), d.getDisplayName()),
                                    reason, 0,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                            List.of(subjLabel),
                                            list.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                            List.of(d.getDisplayName()), periodsList
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("H11", "Repeated Daily Lectures Separated by Recess", "HARD",
                    h11Violations == 0 ? "PASS" : "FAIL", h11Violations, 0,
                    h11Violations == 0 ? "All repeated daily regular subject lectures are cleanly split across recess." : h11Violations + " recess separation violations."));
            totalHardViolations += h11Violations;
        }

        // -------------------------------------------------------------
        // H12: Exact Daily Theory Subject Distribution
        // Per division & regular theory subject (practical/lab & sync activities exempt):
        //   1-5 weekly theory sessions -> max 1 per day
        //   6+  weekly theory sessions -> max 2 per day
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H12")) {
            checks.add(new ConstraintCheck("H12", "Exact Daily Theory Subject Distribution", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h12Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                Map<String, Integer> weeklyTheoryCounts = new LinkedHashMap<>();
                Map<String, String> subjLabels = new LinkedHashMap<>();
                for (TeachingAllocation a : recResult.allocations()) {
                    if (!sc.equals(a.getSchoolClass())) continue;
                    if (config.isAllocationLinkedToSyncActivity(a)) continue;
                    if (!config.isRegularTheorySubject(a.getSubject())) continue;
                    String key = a.getSubject().getNormalizedName().toUpperCase().trim();
                    weeklyTheoryCounts.merge(key, a.getPeriodCount(), Integer::sum);
                    subjLabels.putIfAbsent(key, a.getSubject().getNormalizedName());
                }

                for (Map.Entry<String, Integer> entry : weeklyTheoryCounts.entrySet()) {
                    String subjKey = entry.getKey();
                    int weeklyK = entry.getValue();
                    if (weeklyK <= 0) continue;
                    int maxAllowed = (weeklyK <= 5) ? 1 : 2;
                    String subjLabel = subjLabels.get(subjKey);

                    for (Day d : config.getDays()) {
                        List<ScheduleAssignment> dayAssigns = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                                .filter(sa -> !sa.isSynchronizedActivity()
                                        && config.isRegularTheorySubject(sa.subject())
                                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(subjKey))
                                .toList();
                        if (dayAssigns.size() > maxAllowed) {
                            h12Violations++;
                            List<Integer> pList = dayAssigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().toList();
                            String teachersLabel = dayAssigns.stream().map(a -> a.teacher().getCode()).distinct().collect(Collectors.joining(", "));
                            String reason = String.format(
                                    "Standard %d Division %s — %s has %d weekly theory lecture(s) (max allowed per day: %d), but %d lecture(s) were scheduled on %s (%s).",
                                    sc.getStandard(), sc.getDivision(), subjLabel, weeklyK, maxAllowed,
                                    dayAssigns.size(), d.getDisplayName(),
                                    pList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")));
                            violations.add(new ViolationDetail(
                                    "H12", "Daily Theory Lecture Limit Exceeded", "HARD",
                                    d.getDisplayName(),
                                    pList.stream().map(p -> "P" + p).collect(Collectors.joining(", ")),
                                    sc.getDisplayName(), teachersLabel, subjLabel,
                                    String.format("Std %d Div %s", sc.getStandard(), sc.getDivision()),
                                    String.format("Weekly: %d | Max/day: %d | Actual on %s: %d", weeklyK, maxAllowed, d.getDisplayName(), dayAssigns.size()),
                                    reason, 0,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                            List.of(subjLabel),
                                            dayAssigns.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                            List.of(d.getDisplayName()), pList
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("H12", "Exact Daily Theory Subject Distribution", "HARD",
                    h12Violations == 0 ? "PASS" : "FAIL", h12Violations, 0,
                    h12Violations == 0 ? "Every regular theory subject respects 1–5/wk → max 1/day and 6+/wk → max 2/day across all divisions."
                            : h12Violations + " daily theory distribution violation(s)."));
            totalHardViolations += h12Violations;
        }

        // -------------------------------------------------------------
        // H13: Standard-Wide Synchronized Activities
        // Independently verifies participation, exact day/start/duration sync,
        // non-overlap with theory/practicals, recess integrity, instructor & facility conflicts.
        // -------------------------------------------------------------
        if (!config.isHardConstraintEnabled("H13")) {
            checks.add(new ConstraintCheck("H13", "Standard-Wide Synchronized Activities", "HARD",
                    "DISABLED", 0, 0, "Constraint disabled by administrator."));
        } else {
            int h13Violations = 0;
            List<SynchronizedActivity> mandatoryActs = config.getActiveMandatoryActivities();
            Map<String, List<ScheduleAssignment>> rawByClassSlot = rawClassSlotAssignments;
            // Track (facility, day, period) -> set of distinct activity IDs
            Map<String, Set<String>> facilityUsage = new LinkedHashMap<>();

            for (SynchronizedActivity act : mandatoryActs) {
                List<SchoolClass> parts = act.resolveParticipatingClasses(recResult.classes());
                if (parts.isEmpty()) {
                    h13Violations++;
                    violations.add(new ViolationDetail(
                            "H13", "Synchronized Activity Has No Participating Divisions", "HARD",
                            "Weekly", "-", "Standard " + act.getStandard(), "", act.getName(),
                            act.getFacilityName() != null ? act.getFacilityName() : "",
                            "0 matching divisions",
                            String.format("Mandatory synchronized activity '%s' for Standard %d matches zero configured divisions.", act.getName(), act.getStandard()),
                            0, null
                    ));
                    continue;
                }

                // Collect raw occurrences of this activity per class
                Map<SchoolClass, List<ScheduleAssignment>> occByClass = new LinkedHashMap<>();
                for (SchoolClass sc : parts) occByClass.put(sc, new ArrayList<>());
                Set<String> nonMemberClasses = new LinkedHashSet<>();

                for (ScheduleAssignment sa : schedule.getAssignments()) {
                    if (!act.getId().equals(sa.synchronizedActivityId())) continue;
                    if (occByClass.containsKey(sa.schoolClass())) {
                        occByClass.get(sa.schoolClass()).add(sa);
                    } else {
                        nonMemberClasses.add(sa.schoolClass().getDisplayName());
                    }
                    // Check overlap with regular theory or practical session in the raw assignment list
                    String csKey = sa.schoolClass().getCanonicalName() + "|" + sa.getDay().name() + "|" + sa.getPeriodIndex();
                    List<ScheduleAssignment> inSlot = rawByClassSlot.getOrDefault(csKey, List.of());
                    for (ScheduleAssignment other : inSlot) {
                        if (other != sa && !act.getId().equals(other.synchronizedActivityId())) {
                            h13Violations++;
                            violations.add(new ViolationDetail(
                                    "H13", "Synchronized Activity Slot Overlap", "HARD",
                                    sa.getDay().getDisplayName(), String.valueOf(sa.getPeriodIndex()),
                                    sa.schoolClass().getDisplayName(), other.teacher().getCode(),
                                    act.getName() + " vs " + other.subject().getNormalizedName(),
                                    act.getFacilityName() != null ? act.getFacilityName() : "",
                                    String.format("%s overlaps %s", act.getName(), other.subject().getNormalizedName()),
                                    String.format("Division %s has a conflicting %s session during synchronized activity '%s' on %s Period %d.",
                                            sa.schoolClass().getDisplayName(), other.subject().getNormalizedName(),
                                            act.getName(), sa.getDay().getDisplayName(), sa.getPeriodIndex()),
                                    0, null
                            ));
                        }
                    }
                    // Check facility usage tracking
                    String normFac = act.getNormalizedFacility();
                    if (normFac != null) {
                        String facKey = normFac + "|" + sa.getDay().name() + "|" + sa.getPeriodIndex();
                        facilityUsage.computeIfAbsent(facKey, k -> new LinkedHashSet<>()).add(act.getId());
                    }
                }

                // Check each participating division's sessions (frequency, day/start/duration sync, eligibility, recess)
                Map<SchoolClass, List<String>> sessionSigsByClass = new LinkedHashMap<>();
                for (SchoolClass sc : parts) {
                    List<ScheduleAssignment> list = occByClass.get(sc);
                    // Group contiguous periods on the same day into sessions
                    Map<Day, List<Integer>> periodsByDay = new LinkedHashMap<>();
                    for (ScheduleAssignment sa : list) {
                        periodsByDay.computeIfAbsent(sa.getDay(), k -> new ArrayList<>()).add(sa.getPeriodIndex());
                        // Instructor check when configured (or verify matches linked Faculty Allocation)
                        String reqInst = act.resolveInstructorCodeForClass(sc);
                        if (act.isLinkedToAllocation()) {
                            if (sa.allocation() == null || !act.matchesAllocation(sa.allocation())) {
                                h13Violations++;
                                violations.add(new ViolationDetail(
                                        "H13", "Synchronized Activity Allocation Identity Mismatch", "HARD",
                                        sa.getDay().getDisplayName(), String.valueOf(sa.getPeriodIndex()),
                                        sc.getDisplayName(), sa.teacher().getCode(), sa.subject().getNormalizedName(), "",
                                        "Expected linked allocation: " + act.getLinkedSubjectCode(),
                                        String.format("Synchronized activity '%s' in %s is linked to Faculty Allocation '%s', but assignment does not reference that allocation.",
                                                act.getName(), sc.getDisplayName(), act.getLinkedSubjectCode()),
                                        0, null
                                ));
                            } else if (reqInst == null && sa.allocation().getTeacher() != null
                                    && !sa.teacher().equals(sa.allocation().getTeacher())) {
                                h13Violations++;
                                violations.add(new ViolationDetail(
                                        "H13", "Synchronized Activity Instructor Mismatch", "HARD",
                                        sa.getDay().getDisplayName(), String.valueOf(sa.getPeriodIndex()),
                                        sc.getDisplayName(), sa.teacher().getCode(), sa.subject().getNormalizedName(), "",
                                        String.format("Expected allocated instructor: %s | Actual: %s", sa.allocation().getTeacher().getCode(), sa.teacher().getCode()),
                                        String.format("Linked synchronized activity '%s' in %s must retain allocated faculty %s.",
                                                act.getName(), sc.getDisplayName(), sa.allocation().getTeacher().getCode()),
                                        0, null
                                ));
                            }
                        }
                        if (reqInst != null && !sa.teacher().getCode().equalsIgnoreCase(reqInst)) {
                            h13Violations++;
                            violations.add(new ViolationDetail(
                                    "H13", "Synchronized Activity Instructor Mismatch", "HARD",
                                    sa.getDay().getDisplayName(), String.valueOf(sa.getPeriodIndex()),
                                    sc.getDisplayName(), sa.teacher().getCode(), act.getName(), "",
                                    String.format("Expected instructor: %s | Actual: %s", reqInst, sa.teacher().getCode()),
                                    String.format("Synchronized activity '%s' in %s requires instructor %s, but %s was assigned.",
                                            act.getName(), sc.getDisplayName(), reqInst, sa.teacher().getCode()),
                                    0, null
                            ));
                        }
                    }
                    List<String> sigs = new ArrayList<>();
                    for (Map.Entry<Day, List<Integer>> de : periodsByDay.entrySet()) {
                        Day day = de.getKey();
                        List<Integer> sortedP = de.getValue().stream().distinct().sorted().toList();
                        int idx = 0;
                        while (idx < sortedP.size()) {
                            int startP = sortedP.get(idx);
                            int endP = startP;
                            while (idx + 1 < sortedP.size() && sortedP.get(idx + 1) == endP + 1) {
                                idx++;
                                endP = sortedP.get(idx);
                            }
                            int dur = endP - startP + 1;
                            sigs.add(day.name() + "@P" + startP + "x" + dur);
                            if (dur != act.getSessionDurationPeriods()) {
                                h13Violations++;
                                violations.add(new ViolationDetail(
                                        "H13", "Synchronized Activity Duration Mismatch", "HARD",
                                        day.getDisplayName(), "P" + startP + "-P" + endP,
                                        sc.getDisplayName(), "", act.getName(), "",
                                        String.format("Expected duration: %d | Actual: %d", act.getSessionDurationPeriods(), dur),
                                        String.format("Synchronized activity '%s' in %s has duration %d period(s) on %s, expected %d.",
                                                act.getName(), sc.getDisplayName(), dur, day.getDisplayName(), act.getSessionDurationPeriods()),
                                        0, null
                                ));
                            } else if (!act.isStartPeriodValidOnDay(day, startP, config)) {
                                h13Violations++;
                                violations.add(new ViolationDetail(
                                        "H13", "Synchronized Activity Ineligible Slot or Recess Crossing", "HARD",
                                        day.getDisplayName(), "P" + startP + "-P" + endP,
                                        sc.getDisplayName(), "", act.getName(), "",
                                        String.format("%s P%d (%dp)", day.getDisplayName(), startP, dur),
                                        String.format("Synchronized activity '%s' in %s is scheduled outside its eligible day/start window or crosses recess on %s P%d.",
                                                act.getName(), sc.getDisplayName(), day.getDisplayName(), startP),
                                        0, null
                                ));
                            }
                            idx++;
                        }
                    }
                    Collections.sort(sigs);
                    sessionSigsByClass.put(sc, sigs);
                    if (sigs.size() != act.getWeeklyFrequency()) {
                        h13Violations++;
                        violations.add(new ViolationDetail(
                                "H13", "Synchronized Activity Frequency / Participation Mismatch", "HARD",
                                "Weekly", "-", sc.getDisplayName(), "", act.getName(), "",
                                String.format("Expected sessions: %d | Actual: %d (%s)", act.getWeeklyFrequency(), sigs.size(), sigs.isEmpty() ? "MISSING" : String.join(", ", sigs)),
                                String.format("Division %s is missing or has wrong session count for mandatory synchronized activity '%s' (expected %d, actual %d).",
                                        sc.getDisplayName(), act.getName(), act.getWeeklyFrequency(), sigs.size()),
                                0, null
                        ));
                    }
                }

                // Exact cross-division synchronization signature check
                Set<List<String>> uniqueSigs = new LinkedHashSet<>(sessionSigsByClass.values());
                if (uniqueSigs.size() > 1) {
                    h13Violations++;
                    String summary = sessionSigsByClass.entrySet().stream()
                            .map(e -> e.getKey().getDisplayName() + ": " + (e.getValue().isEmpty() ? "MISSING" : String.join(", ", e.getValue())))
                            .collect(Collectors.joining(" | "));
                    violations.add(new ViolationDetail(
                            "H13", "Synchronized Activity Time Mismatch Across Divisions", "HARD",
                            "Multiple Days/Slots", "-",
                            parts.stream().map(SchoolClass::getDisplayName).collect(Collectors.joining(", ")),
                            "", act.getName(), act.getFacilityName() != null ? act.getFacilityName() : "",
                            summary,
                            String.format("Participating divisions for '%s' (Std %d) are NOT synchronized at identical day, start period, and duration: %s",
                                    act.getName(), act.getStandard(), summary),
                            0, null
                    ));
                }

                if (!nonMemberClasses.isEmpty()) {
                    h13Violations++;
                    violations.add(new ViolationDetail(
                            "H13", "Non-Participating Division Assigned Synchronized Activity", "HARD",
                            "Weekly", "-", String.join(", ", nonMemberClasses), "", act.getName(), "",
                            "Unexpected participation",
                            String.format("Divisions %s are not configured as participants of '%s' (Std %d).",
                                    String.join(", ", nonMemberClasses), act.getName(), act.getStandard()),
                            0, null
                    ));
                }
            }

            // Facility conflict check (two distinct synchronized activities using same facility at same time)
            for (Map.Entry<String, Set<String>> fe : facilityUsage.entrySet()) {
                if (fe.getValue().size() > 1) {
                    h13Violations++;
                    String[] parts = fe.getKey().split("\\|");
                    String facName = parts[0];
                    String dayName = parts[1];
                    String periodNum = parts[2];
                    violations.add(new ViolationDetail(
                            "H13", "Synchronized Activity Facility Conflict", "HARD",
                            dayName, periodNum, "Multiple", "", String.join(" vs ", fe.getValue()), facName,
                            String.format("Facility %s double-booked by %s", facName, String.join(" and ", fe.getValue())),
                            String.format("Shared facility '%s' is simultaneously required by multiple synchronized activities (%s) on %s Period %s.",
                                    facName, String.join(", ", fe.getValue()), dayName, periodNum),
                            0, null
                    ));
                }
            }

            checks.add(new ConstraintCheck("H13", "Standard-Wide Synchronized Activities", "HARD",
                    h13Violations == 0 ? "PASS" : "FAIL", h13Violations, 0,
                    mandatoryActs.isEmpty()
                            ? "No mandatory standard-wide synchronized activities configured."
                            : (h13Violations == 0
                                ? String.format("All %d synchronized activity configuration(s) verified across all participating divisions.", mandatoryActs.size())
                                : h13Violations + " synchronized activity violation(s).")));
            totalHardViolations += h13Violations;
        }

        // -------------------------------------------------------------
        // Soft Constraints (S1–S9; S7 can optionally run as HARD)
        // -------------------------------------------------------------
        // S1: Subject distribution
        int wS1 = config.getWeight("S1", 100);
        if (!config.isSoftConstraintEnabled("S1") || wS1 == 0) {
            checks.add(new ConstraintCheck("S1", "Subject Lectures Evenly Distributed", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s1Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (TeachingAllocation a : recResult.allocations().stream().filter(al -> al.getSchoolClass().equals(sc)).toList()) {
                    int k = a.getPeriodCount();
                    int targetMax = (k <= config.getDays().size()) ? 1 : 2;
                    for (Day d : config.getDays()) {
                        List<ScheduleAssignment> dAssigns = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                                .filter(sa -> Objects.equals(sa.allocation(), a))
                                .toList();

                        if (dAssigns.size() > targetMax) {
                            int excess = dAssigns.size() - targetMax;
                            s1Violations += excess;
                            int pen = excess * wS1;
                            totalSoftPenalty += pen;

                            violations.add(new ViolationDetail(
                                    "S1", "Subject Daily Concentration", "SOFT",
                                    d.getDisplayName(),
                                    dAssigns.stream().map(sa -> "P" + sa.getPeriodIndex()).collect(Collectors.joining(", ")),
                                    sc.getDisplayName(),
                                    a.getTeacher().getFullName() + " (" + a.getTeacher().getCode() + ")",
                                    a.getSubject().getNormalizedName(),
                                    "",
                                    String.format("%d periods on %s (target max: %d)", dAssigns.size(), d.getDisplayName(), targetMax),
                                    String.format("Subject is scheduled %d times on %s, exceeding the preferred daily target of %d.",
                                            dAssigns.size(), d.getDisplayName(), targetMax),
                                    pen,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            List.of(a.getSubject().getNormalizedName()),
                                            List.of(a.getTeacher().getCode()),
                                            List.of(d.getDisplayName()),
                                            dAssigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("S1", "Subject Lectures Evenly Distributed", "SOFT", "OPTIMIZED", s1Violations, s1Violations * wS1,
                    "Daily distribution excess periods: " + s1Violations + " (Penalty: " + (s1Violations * wS1) + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        // S2: 2-period non-consecutive days
        int wS2 = config.getWeight("S2", 80);
        if (!config.isSoftConstraintEnabled("S2") || wS2 == 0) {
            checks.add(new ConstraintCheck("S2", "Two-Period Non-Consecutive Days", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s2Violations = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (TeachingAllocation a : recResult.allocations().stream().filter(al -> al.getSchoolClass().equals(sc) && al.getPeriodCount() == 2).toList()) {
                    List<ScheduleAssignment> aAssigns = schedule.getAssignmentsForClass(sc).stream()
                            .filter(sa -> Objects.equals(sa.allocation(), a))
                            .toList();

                    Map<Day, ScheduleAssignment> dayMap = new HashMap<>();
                    for (ScheduleAssignment sa : aAssigns) dayMap.put(sa.getDay(), sa);

                    List<Day> dayList = config.getDays();
                    for (int d = 0; d < dayList.size() - 1; d++) {
                        Day d1 = dayList.get(d);
                        Day d2 = dayList.get(d + 1);
                        if (dayMap.containsKey(d1) && dayMap.containsKey(d2)) {
                            s2Violations++;
                            int pen = wS2;
                            totalSoftPenalty += pen;

                            ScheduleAssignment sa1 = dayMap.get(d1);
                            ScheduleAssignment sa2 = dayMap.get(d2);

                            violations.add(new ViolationDetail(
                                    "S2", "Consecutive Days for 2-Period Subject", "SOFT",
                                    d1.getDisplayName() + " & " + d2.getDisplayName(),
                                    "P" + sa1.getPeriodIndex() + " & P" + sa2.getPeriodIndex(),
                                    sc.getDisplayName(),
                                    a.getTeacher().getFullName() + " (" + a.getTeacher().getCode() + ")",
                                    a.getSubject().getNormalizedName(),
                                    "",
                                    String.format("%s (P%d) and %s (P%d)", d1.getDisplayName(), sa1.getPeriodIndex(), d2.getDisplayName(), sa2.getPeriodIndex()),
                                    "The two weekly lectures occur on consecutive days instead of being spaced apart across the week.",
                                    pen,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            List.of(a.getSubject().getNormalizedName()),
                                            List.of(a.getTeacher().getCode()),
                                            List.of(d1.getDisplayName(), d2.getDisplayName()),
                                            java.util.stream.Stream.of(sa1.getPeriodIndex(), sa2.getPeriodIndex()).distinct().sorted().toList()
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("S2", "Two-Period Non-Consecutive Days", "SOFT", "OPTIMIZED", s2Violations, s2Violations * wS2,
                    "Consecutive day occurrences for 2-period subjects: " + s2Violations + " (Penalty: " + (s2Violations * wS2) + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        // S3: Spacing Between Repeated Subject Lectures (K >= 3)
        int wS3 = config.getWeight("S3", 50);
        if (!config.isSoftConstraintEnabled("S3") || wS3 == 0) {
            checks.add(new ConstraintCheck("S3", "Spacing Between Repeated Subject Lectures", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s3Clusters = 0;
            List<Day> dayList = config.getDays();
            for (SchoolClass sc : recResult.classes()) {
                for (TeachingAllocation a : recResult.allocations().stream().filter(al -> al.getSchoolClass().equals(sc)).toList()) {
                    int k = a.getPeriodCount();
                    int windowLen = SoftConstraintBuilder.getS3WindowLength(k, numDays);
                    int threshold = SoftConstraintBuilder.getS3DayThreshold(k, numDays);
                    if (windowLen <= 0 || threshold <= 0 || windowLen > numDays) {
                        continue;
                    }

                    @SuppressWarnings("unchecked")
                    List<ScheduleAssignment>[] byDay = new List[numDays];
                    boolean[] flagged = new boolean[numDays];
                    for (int d = 0; d < numDays; d++) {
                        Day day = dayList.get(d);
                        List<ScheduleAssignment> dAssigns = schedule.getAssignmentsForClassAndDay(sc, day).stream()
                                .filter(sa -> Objects.equals(sa.allocation(), a))
                                .sorted(Comparator.comparingInt(ScheduleAssignment::getPeriodIndex))
                                .toList();
                        byDay[d] = dAssigns;
                        flagged[d] = dAssigns.size() >= threshold;
                    }

                    for (int d = 0; d <= numDays - windowLen; d++) {
                        boolean clustered = true;
                        for (int offset = 0; offset < windowLen; offset++) {
                            if (!flagged[d + offset]) {
                                clustered = false;
                                break;
                            }
                        }
                        if (clustered) {
                            s3Clusters++;
                            totalSoftPenalty += wS3;

                            List<String> dayNames = new ArrayList<>(windowLen);
                            List<String> periodTokens = new ArrayList<>(windowLen);
                            for (int offset = 0; offset < windowLen; offset++) {
                                dayNames.add(dayList.get(d + offset).getDisplayName());
                                periodTokens.add(byDay[d + offset].stream()
                                        .map(sa -> "P" + sa.getPeriodIndex())
                                        .collect(Collectors.joining(", ")));
                            }
                            String dayLabel = String.join(" & ", dayNames);
                            String periodLabel = String.join(" & ", periodTokens);
                            String summaryCtx = (threshold == 1)
                                    ? String.format("%d consecutive teaching days (%s)", windowLen, dayLabel)
                                    : String.format("%d consecutive %d+-lecture days (%s)", windowLen, threshold, dayLabel);

                            List<Integer> s3Periods = new ArrayList<>();
                            for (int offset = 0; offset < windowLen; offset++) {
                                for (ScheduleAssignment sa : byDay[d + offset]) {
                                    if (!s3Periods.contains(sa.getPeriodIndex())) s3Periods.add(sa.getPeriodIndex());
                                }
                            }
                            Collections.sort(s3Periods);
                            violations.add(new ViolationDetail(
                                    "S3", "Repeated Lecture Clustering", "SOFT",
                                    dayLabel, periodLabel, sc.getDisplayName(),
                                    a.getTeacher().getFullName() + " (" + a.getTeacher().getCode() + ")",
                                    a.getSubject().getNormalizedName(),
                                    "",
                                    summaryCtx,
                                    String.format("Subject with %d weekly periods has %d+ clustered sessions across %s instead of balanced spacing.",
                                            k, windowLen, dayLabel),
                                    wS3,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            List.of(a.getSubject().getNormalizedName()),
                                            List.of(a.getTeacher().getCode()),
                                            dayNames,
                                            s3Periods
                                    )
                            ));
                        }
                    }
                }
            }
            int s3Penalty = s3Clusters * wS3;
            checks.add(new ConstraintCheck("S3", "Spacing Between Repeated Subject Lectures", "SOFT",
                    "OPTIMIZED", s3Clusters, s3Penalty,
                    "Clustered multi-day repetition windows: " + s3Clusters + " (Penalty: " + s3Penalty + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        // S4: Teacher Daily Workload Balance
        int wS4 = config.getWeight("S4", 40);
        if (!config.isSoftConstraintEnabled("S4") || wS4 == 0) {
            checks.add(new ConstraintCheck("S4", "Teacher Daily Workload Balance", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s4Deviations = 0;
            for (Teacher t : recResult.teachers()) {
                if (t.getTotalWorkload() > numDays) {
                    int avgDaily = Math.round((float) t.getTotalWorkload() / numDays);
                    for (Day d : config.getDays()) {
                        List<ScheduleAssignment> tDayAssigns = schedule.getAssignmentsForTeacherAndDay(t, d);
                        int dLoad = tDayAssigns.size();
                        int dev = Math.abs(dLoad - avgDaily);
                        s4Deviations += dev;

                        if (dev >= 1) {
                            boolean isMajor = dev >= 2;
                            violations.add(new ViolationDetail(
                                    "S4",
                                    isMajor ? "Teacher Daily Workload Imbalance" : "Teacher Daily Workload Imbalance (Minor +/-1)",
                                    "SOFT",
                                    d.getDisplayName(),
                                    tDayAssigns.stream().map(sa -> "P" + sa.getPeriodIndex()).collect(Collectors.joining(", ")),
                                    tDayAssigns.stream().map(sa -> sa.schoolClass().getDisplayName()).distinct().collect(Collectors.joining(", ")),
                                    t.getFullName() + " (" + t.getCode() + ")",
                                    tDayAssigns.stream().map(sa -> sa.subject().getNormalizedName()).distinct().collect(Collectors.joining(", ")),
                                    "",
                                    String.format("%d periods on %s (Average target: %d)", dLoad, d.getDisplayName(), avgDaily),
                                    isMajor
                                            ? String.format("Teacher has %d lectures on %s, deviating by %d from the daily average of %d periods.",
                                                    dLoad, d.getDisplayName(), dev, avgDaily)
                                            : String.format("Minor daily rounding variance: teacher has %d lectures on %s vs rounded daily average of %d (+/-1 period; %d penalty units).",
                                                    dLoad, d.getDisplayName(), avgDaily, dev * wS4),
                                    dev * wS4,
                                    new StructuredViolationInfo(
                                            tDayAssigns.stream().map(sa -> sa.schoolClass().getCanonicalName()).distinct().toList(),
                                            tDayAssigns.stream().map(sa -> sa.schoolClass().getDisplayName()).distinct().toList(),
                                            tDayAssigns.stream().map(sa -> sa.subject().getNormalizedName()).distinct().toList(),
                                            List.of(t.getCode()),
                                            List.of(d.getDisplayName()),
                                            tDayAssigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                    )
                            ));
                        }
                    }
                }
            }
            int s4Penalty = s4Deviations * wS4;
            checks.add(new ConstraintCheck("S4", "Teacher Daily Workload Balance", "SOFT", "OPTIMIZED", s4Deviations, s4Penalty,
                    "Workload distribution deviations: " + s4Deviations + " (Penalty: " + s4Penalty + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
            totalSoftPenalty += s4Penalty;
        }

        // S5: Teacher Idle Gap Minimization
        int wS5 = config.getWeight("S5", 30);
        if (!config.isSoftConstraintEnabled("S5") || wS5 == 0) {
            checks.add(new ConstraintCheck("S5", "Teacher Idle Gap Minimization", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s5TotalGaps = 0;
            for (Teacher t : recResult.teachers()) {
                if (t.getTotalWorkload() < 2) {
                    continue;
                }
                for (Day d : config.getDays()) {
                    int pDay = config.getDailyPeriods(d);
                    if (pDay < 3) {
                        continue;
                    }
                    List<ScheduleAssignment> tDayAssigns = schedule.getAssignmentsForTeacherAndDay(t, d);
                    if (tDayAssigns.isEmpty()) {
                        continue;
                    }
                    Set<Integer> busyPeriods = new HashSet<>();
                    for (ScheduleAssignment sa : tDayAssigns) {
                        busyPeriods.add(sa.getPeriodIndex());
                    }
                    if (busyPeriods.size() < 2) {
                        continue;
                    }
                    int firstP = Collections.min(busyPeriods);
                    int lastP = Collections.max(busyPeriods);
                    List<Integer> gapPeriods = new ArrayList<>();
                    for (int p = firstP + 1; p < lastP; p++) {
                        if (!busyPeriods.contains(p)) {
                            gapPeriods.add(p);
                        }
                    }
                    if (!gapPeriods.isEmpty()) {
                        int gaps = gapPeriods.size();
                        s5TotalGaps += gaps;
                        int pen = gaps * wS5;
                        totalSoftPenalty += pen;

                        violations.add(new ViolationDetail(
                                "S5", "Teacher Internal Idle Gap", "SOFT",
                                d.getDisplayName(),
                                gapPeriods.stream().map(p -> "P" + p).collect(Collectors.joining(", ")),
                                tDayAssigns.stream().map(sa -> sa.schoolClass().getDisplayName()).distinct().collect(Collectors.joining(", ")),
                                t.getFullName() + " (" + t.getCode() + ")",
                                tDayAssigns.stream().map(sa -> sa.subject().getNormalizedName()).distinct().collect(Collectors.joining(", ")),
                                "",
                                String.format("%d idle gap(s) between P%d and P%d on %s", gaps, firstP, lastP, d.getDisplayName()),
                                String.format("Teacher has %d unassigned gap period(s) (%s) between first lecture P%d and last lecture P%d on %s.",
                                        gaps, gapPeriods.stream().map(p -> "P" + p).collect(Collectors.joining(", ")),
                                        firstP, lastP, d.getDisplayName()),
                                pen,
                                new StructuredViolationInfo(
                                        tDayAssigns.stream().map(sa -> sa.schoolClass().getCanonicalName()).distinct().toList(),
                                        tDayAssigns.stream().map(sa -> sa.schoolClass().getDisplayName()).distinct().toList(),
                                        tDayAssigns.stream().map(sa -> sa.subject().getNormalizedName()).distinct().toList(),
                                        List.of(t.getCode()),
                                        List.of(d.getDisplayName()),
                                        gapPeriods.stream().sorted().distinct().toList()
                                )
                        ));
                    }
                }
            }
            int s5Penalty = s5TotalGaps * wS5;
            checks.add(new ConstraintCheck("S5", "Teacher Idle Gap Minimization", "SOFT", "OPTIMIZED", s5TotalGaps, s5Penalty,
                    "Teacher internal idle gap periods: " + s5TotalGaps + " (Penalty: " + s5Penalty + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        // S6: Class Academic Variety & Sequencing (> 3 consecutive heavy quantitative/academic periods)
        int wS6 = config.getWeight("S6", 20);
        if (!config.isSoftConstraintEnabled("S6") || wS6 == 0) {
            checks.add(new ConstraintCheck("S6", "Class Academic Variety & Sequencing", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            int s6Runs = 0;
            int runWindow = SoftConstraintBuilder.S6_MAX_CONSECUTIVE_HEAVY + 1;
            for (SchoolClass sc : recResult.classes()) {
                int totalHeavyRequired = recResult.allocations().stream()
                        .filter(al -> al.getSchoolClass().equals(sc) && config.isHeavyAcademicSubject(al.getSubject()))
                        .mapToInt(TeachingAllocation::getPeriodCount)
                        .sum();
                if (totalHeavyRequired < runWindow) {
                    continue;
                }

                for (Day d : config.getDays()) {
                    int pDay = config.getDailyPeriods(d);
                    if (pDay < runWindow) {
                        continue;
                    }
                    Map<Integer, List<ScheduleAssignment>> byPeriod = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                            .collect(Collectors.groupingBy(ScheduleAssignment::getPeriodIndex));

                    boolean[] isHeavy = new boolean[pDay + 1];
                    for (int p = 1; p <= pDay; p++) {
                        List<ScheduleAssignment> slotAssigns = byPeriod.getOrDefault(p, Collections.emptyList());
                        isHeavy[p] = slotAssigns.stream().anyMatch(sa -> config.isHeavyAcademicSubject(sa.subject()));
                    }

                    for (int startP = 1; startP <= pDay - runWindow + 1; startP++) {
                        boolean allHeavy = true;
                        for (int offset = 0; offset < runWindow; offset++) {
                            if (!isHeavy[startP + offset]) {
                                allHeavy = false;
                                break;
                            }
                        }
                        if (allHeavy) {
                            s6Runs++;
                            totalSoftPenalty += wS6;

                            List<ScheduleAssignment> winAssigns = new ArrayList<>();
                            List<String> periodTokens = new ArrayList<>(runWindow);
                            for (int offset = 0; offset < runWindow; offset++) {
                                int pIdx = startP + offset;
                                periodTokens.add("P" + pIdx);
                                winAssigns.addAll(byPeriod.getOrDefault(pIdx, Collections.emptyList()));
                            }
                            String periodLabel = String.join(", ", periodTokens);
                            String subjs = winAssigns.stream().map(sa -> sa.subject().getNormalizedName()).collect(Collectors.joining(", "));
                            String teachers = winAssigns.stream().map(sa -> sa.teacher().getCode()).distinct().collect(Collectors.joining(", "));

                            violations.add(new ViolationDetail(
                                    "S6", "Heavy Academic Clustering", "SOFT",
                                    d.getDisplayName(),
                                    periodLabel,
                                    sc.getDisplayName(),
                                    teachers,
                                    subjs,
                                    "",
                                    String.format("%d consecutive heavy academic periods (P%d–P%d)", runWindow, startP, startP + runWindow - 1),
                                    String.format("Class %s has %d consecutive heavy quantitative/science periods (P%d–P%d: %s) on %s without an activity or language break.",
                                            sc.getDisplayName(), runWindow, startP, startP + runWindow - 1, subjs, d.getDisplayName()),
                                    wS6,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()),
                                            List.of(sc.getDisplayName()),
                                            winAssigns.stream().map(sa -> sa.subject().getNormalizedName()).distinct().toList(),
                                            winAssigns.stream().map(sa -> sa.teacher().getCode()).distinct().toList(),
                                            List.of(d.getDisplayName()),
                                            winAssigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                                    )
                            ));
                        }
                    }
                }
            }
            int s6Penalty = s6Runs * wS6;
            checks.add(new ConstraintCheck("S6", "Class Academic Variety & Sequencing", "SOFT", "OPTIMIZED", s6Runs, s6Penalty,
                    "Heavy >3 consecutive academic run windows: " + s6Runs + " (Penalty: " + s6Penalty + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        // S7: Same-Subject Consecutive Periods (OFF / SOFT / HARD; exempts practical/lab subjects)
        String s7Mode = config.getS7ConsecutiveMode();
        int wS7 = config.getWeight("S7", 70);
        if (SchoolConfig.S7_MODE_OFF.equals(s7Mode)
                || (SchoolConfig.S7_MODE_SOFT.equals(s7Mode) && (!config.isSoftConstraintEnabled("S7") || wS7 == 0))) {
            checks.add(new ConstraintCheck("S7", "Same-Subject Consecutive Periods", "SOFT",
                    "DISABLED", 0, 0, "Disabled by administrator (mode: " + s7Mode + ").",
                    "DISABLED", false, null));
        } else {
            boolean isHardMode = SchoolConfig.S7_MODE_HARD.equals(s7Mode);
            int s7Count = 0;
            for (SchoolClass sc : recResult.classes()) {
                for (Day d : config.getDays()) {
                    int pDay = config.getDailyPeriods(d);
                    if (pDay < 2) continue;
                    boolean hasRecess = config.isRecessEnabled(d);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;

                    Map<Integer, ScheduleAssignment> byPeriod = new HashMap<>();
                    for (ScheduleAssignment sa : schedule.getAssignmentsForClassAndDay(sc, d)) {
                        byPeriod.put(sa.getPeriodIndex(), sa);
                    }
                    for (int p = 1; p < pDay; p++) {
                        if (hasRecess && recessP > 0 && p == recessP) continue;
                        ScheduleAssignment a1 = byPeriod.get(p);
                        ScheduleAssignment a2 = byPeriod.get(p + 1);
                        if (a1 == null || a2 == null) continue;
                        if (a1.isSynchronizedActivity() || a2.isSynchronizedActivity()) continue;
                        if (config.isPracticalOrLab(a1.subject()) || config.isPracticalOrLab(a2.subject())) continue;
                        String k1 = a1.subject().getNormalizedName().toUpperCase().trim();
                        String k2 = a2.subject().getNormalizedName().toUpperCase().trim();
                        if (k1.equals(k2)) {
                            s7Count++;
                            int pen = isHardMode ? 0 : wS7;
                            if (isHardMode) {
                                totalHardViolations++;
                            } else {
                                totalSoftPenalty += pen;
                            }
                            String subjLabel = a1.subject().getNormalizedName();
                            violations.add(new ViolationDetail(
                                    "S7",
                                    isHardMode ? "Consecutive Same-Subject Lectures (Hard)" : "Consecutive Same-Subject Lectures",
                                    isHardMode ? "HARD" : "SOFT",
                                    d.getDisplayName(), "P" + p + ", P" + (p + 1),
                                    sc.getDisplayName(),
                                    java.util.stream.Stream.of(a1.teacher().getCode(), a2.teacher().getCode()).distinct().collect(Collectors.joining(", ")),
                                    subjLabel, "",
                                    String.format("%s at P%d and P%d on %s", subjLabel, p, p + 1, d.getDisplayName()),
                                    String.format("Regular subject %s is scheduled consecutively in Periods %d and %d on %s.", subjLabel, p, p + 1, d.getDisplayName()),
                                    pen,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                            List.of(subjLabel),
                                            java.util.stream.Stream.of(a1.teacher().getCode(), a2.teacher().getCode()).distinct().toList(),
                                            List.of(d.getDisplayName()), List.of(p, p + 1)
                                    )
                            ));
                        }
                    }
                }
            }
            if (isHardMode) {
                checks.add(new ConstraintCheck("S7", "Same-Subject Consecutive Periods (Hard Mode)", "HARD",
                        s7Count == 0 ? "PASS" : "FAIL", s7Count, 0,
                        s7Count == 0 ? "Zero consecutive regular same-subject periods (practical blocks exempt)." : s7Count + " consecutive same-subject hard violations.",
                        "IMPLEMENTED_AND_EVALUATED", true, "Enforced as HARD constraint."));
            } else {
                checks.add(new ConstraintCheck("S7", "Same-Subject Consecutive Periods", "SOFT",
                        "OPTIMIZED", s7Count, s7Count * wS7,
                        "Consecutive same-subject regular pairs: " + s7Count + " (Penalty: " + (s7Count * wS7) + ")",
                        "IMPLEMENTED_AND_EVALUATED", true, "Soft mode; practical/lab blocks exempt."));
            }
        }

        // S8: Language Subject Distribution (configurable subjects.linguistic; NO hardcoded names)
        int wS8 = config.getWeight("S8", 45);
        if (!config.isSoftConstraintEnabled("S8") || wS8 == 0) {
            checks.add(new ConstraintCheck("S8", "Language Subject Distribution", "SOFT",
                    "DISABLED", 0, 0, "Optimization objective disabled (Inactive).",
                    "DISABLED", false, null));
        } else {
            boolean avoidConsecLang = config.isS8AvoidConsecutiveLanguages();
            int maxLangPerDaySoft = config.getS8MaxLanguagesPerDaySoft();
            int s8Count = 0;

            for (SchoolClass sc : recResult.classes()) {
                for (Day d : config.getDays()) {
                    int pDay = config.getDailyPeriods(d);
                    boolean hasRecess = config.isRecessEnabled(d);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
                    List<ScheduleAssignment> dayAssigns = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                            .filter(a -> !a.isSynchronizedActivity())
                            .toList();
                    Map<Integer, ScheduleAssignment> byPeriod = new HashMap<>();
                    List<ScheduleAssignment> langToday = new ArrayList<>();
                    for (ScheduleAssignment sa : dayAssigns) {
                        byPeriod.put(sa.getPeriodIndex(), sa);
                        if (!sa.isSynchronizedActivity() && config.isLinguisticSubject(sa.subject())) {
                            langToday.add(sa);
                        }
                    }

                    if (avoidConsecLang && pDay >= 2) {
                        for (int p = 1; p < pDay; p++) {
                            if (hasRecess && recessP > 0 && p == recessP) continue;
                            ScheduleAssignment a1 = byPeriod.get(p);
                            ScheduleAssignment a2 = byPeriod.get(p + 1);
                            if (a1 != null && a2 != null
                                    && !a1.isSynchronizedActivity() && !a2.isSynchronizedActivity()
                                    && config.isLinguisticSubject(a1.subject())
                                    && config.isLinguisticSubject(a2.subject())) {
                                s8Count++;
                                totalSoftPenalty += wS8;
                                String subjs = a1.subject().getNormalizedName() + ", " + a2.subject().getNormalizedName();
                                violations.add(new ViolationDetail(
                                        "S8", "Consecutive Language Periods", "SOFT",
                                        d.getDisplayName(), "P" + p + ", P" + (p + 1),
                                        sc.getDisplayName(),
                                        java.util.stream.Stream.of(a1.teacher().getCode(), a2.teacher().getCode()).distinct().collect(Collectors.joining(", ")),
                                        subjs, "",
                                        String.format("%s (P%d) followed by %s (P%d)", a1.subject().getNormalizedName(), p, a2.subject().getNormalizedName(), p + 1),
                                        "Two configured language subjects are scheduled consecutively without an intervening subject or recess break.",
                                        wS8,
                                        new StructuredViolationInfo(
                                                List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                                java.util.stream.Stream.of(a1.subject().getNormalizedName(), a2.subject().getNormalizedName()).distinct().toList(),
                                                java.util.stream.Stream.of(a1.teacher().getCode(), a2.teacher().getCode()).distinct().toList(),
                                                List.of(d.getDisplayName()), List.of(p, p + 1)
                                        )
                                ));
                            }
                        }
                    }

                    if (langToday.size() > maxLangPerDaySoft) {
                        int excess = langToday.size() - maxLangPerDaySoft;
                        s8Count += excess;
                        int pen = excess * wS8;
                        totalSoftPenalty += pen;
                        langToday.sort(Comparator.comparingInt(ScheduleAssignment::getPeriodIndex));
                        violations.add(new ViolationDetail(
                                "S8", "Language Subject Daily Clustering", "SOFT",
                                d.getDisplayName(),
                                langToday.stream().map(a -> "P" + a.getPeriodIndex()).collect(Collectors.joining(", ")),
                                sc.getDisplayName(),
                                langToday.stream().map(a -> a.teacher().getCode()).distinct().collect(Collectors.joining(", ")),
                                langToday.stream().map(a -> a.subject().getNormalizedName()).collect(Collectors.joining(", ")),
                                "",
                                String.format("%d language periods on %s (soft threshold: %d)", langToday.size(), d.getDisplayName(), maxLangPerDaySoft),
                                String.format("Class %s has %d configured language periods on %s, exceeding the preferred daily soft threshold of %d.",
                                        sc.getDisplayName(), langToday.size(), d.getDisplayName(), maxLangPerDaySoft),
                                pen,
                                new StructuredViolationInfo(
                                        List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                        langToday.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                        langToday.stream().map(a -> a.teacher().getCode()).distinct().toList(),
                                        List.of(d.getDisplayName()),
                                        langToday.stream().map(ScheduleAssignment::getPeriodIndex).toList()
                                )
                        ));
                    }
                }
            }
            checks.add(new ConstraintCheck("S8", "Language Subject Distribution", "SOFT", "OPTIMIZED", s8Count, s8Count * wS8,
                    "Language adjacency/clustering units: " + s8Count + " (Penalty: " + (s8Count * wS8) + ")",
                    "IMPLEMENTED_AND_EVALUATED", true,
                    "Driven by subjects.linguistic (max " + maxLangPerDaySoft + "/day soft, avoid consecutive=" + avoidConsecLang + ")."));
        }

        // S9: General Weekly Subject Spread (covers every active day when non-lab subject K >= numDays)
        int wS9 = config.getWeight("S9", 35);
        if (!config.isSoftConstraintEnabled("S9") || wS9 == 0 || numDays < 2) {
            checks.add(new ConstraintCheck("S9", "General Weekly Subject Spread", "SOFT",
                    (!config.isSoftConstraintEnabled("S9") || wS9 == 0) ? "DISABLED" : "OPTIMIZED", 0, 0,
                    (!config.isSoftConstraintEnabled("S9") || wS9 == 0) ? "Optimization objective disabled (Inactive)." : "Insufficient active days.",
                    (!config.isSoftConstraintEnabled("S9") || wS9 == 0) ? "DISABLED" : "IMPLEMENTED_AND_EVALUATED",
                    config.isSoftConstraintEnabled("S9") && wS9 > 0, null));
        } else {
            int s9Missing = 0;
            for (SchoolClass sc : recResult.classes()) {
                Map<String, Integer> weeklyCountsBySubj = new LinkedHashMap<>();
                Map<String, String> displayNameBySubj = new LinkedHashMap<>();
                for (TeachingAllocation a : recResult.allocations()) {
                    if (!sc.equals(a.getSchoolClass())) continue;
                    if (config.isAllocationLinkedToSyncActivity(a)) continue;
                    if (config.isPracticalOrLab(a.getSubject())) continue;
                    String key = a.getSubject().getNormalizedName().toUpperCase().trim();
                    weeklyCountsBySubj.merge(key, a.getPeriodCount(), Integer::sum);
                    displayNameBySubj.putIfAbsent(key, a.getSubject().getNormalizedName());
                }

                for (Map.Entry<String, Integer> entry : weeklyCountsBySubj.entrySet()) {
                    if (entry.getValue() < numDays) continue;
                    String key = entry.getKey();
                    String subjLabel = displayNameBySubj.get(key);
                    for (Day d : config.getDays()) {
                        boolean present = schedule.getAssignmentsForClassAndDay(sc, d).stream()
                                .anyMatch(sa -> !sa.isSynchronizedActivity() && !config.isPracticalOrLab(sa.subject())
                                        && sa.subject().getNormalizedName().toUpperCase().trim().equals(key));
                        if (!present) {
                            s9Missing++;
                            totalSoftPenalty += wS9;
                            violations.add(new ViolationDetail(
                                    "S9", "Unscheduled Subject Day", "SOFT",
                                    d.getDisplayName(), "-", sc.getDisplayName(), "-", subjLabel, "",
                                    String.format("%s (%d/week) has 0 lectures on %s", subjLabel, entry.getValue(), d.getDisplayName()),
                                    String.format("Subject %s has %d weekly periods (>= %d school days) but is missing from %s.",
                                            subjLabel, entry.getValue(), numDays, d.getDisplayName()),
                                    wS9,
                                    new StructuredViolationInfo(
                                            List.of(sc.getCanonicalName()), List.of(sc.getDisplayName()),
                                            List.of(subjLabel), List.of(),
                                            List.of(d.getDisplayName()), List.of()
                                    )
                            ));
                        }
                    }
                }
            }
            checks.add(new ConstraintCheck("S9", "General Weekly Subject Spread", "SOFT", "OPTIMIZED", s9Missing, s9Missing * wS9,
                    "Missing daily coverage occurrences for K >= days subjects: " + s9Missing + " (Penalty: " + (s9Missing * wS9) + ")",
                    "IMPLEMENTED_AND_EVALUATED", true, null));
        }

        return new ScheduleValidationResult(
                totalHardViolations == 0,
                totalHardViolations,
                totalSoftPenalty,
                checks,
                violations
        );
    }

    private static int checkConsecutiveSession(Teacher t, Day d, int startP, int endP, int maxCont,
                                               Schedule schedule, SchoolConfig config, List<ViolationDetail> violations) {
        int vCount = 0;
        int window = maxCont + 1;
        if (endP - startP + 1 >= window) {
            for (int p = startP; p <= endP - window + 1; p++) {
                boolean allTaught = true;
                List<ScheduleAssignment> assigns = new ArrayList<>();
                for (int k = 0; k < window; k++) {
                    int currP = p + k;
                    Period period = config.getPeriods().get(currP);
                    TimeSlot slot = new TimeSlot(d, period);
                    List<ScheduleAssignment> atSlot = schedule.getAssignmentsAtSlot(slot).stream()
                            .filter(sa -> sa.teacher().equals(t))
                            .toList();
                    if (atSlot.isEmpty()) {
                        allTaught = false;
                        break;
                    }
                    assigns.addAll(atSlot);
                }
                if (allTaught) {
                    vCount++;
                    violations.add(new ViolationDetail(
                            "H2", "Max Continuous Lectures Exceeded", "HARD",
                            d.getDisplayName(),
                            "P" + p + "-P" + (p + maxCont),
                            assigns.stream().map(a -> a.schoolClass().getDisplayName()).distinct().collect(Collectors.joining(", ")),
                            t.getFullName() + " (" + t.getCode() + ")",
                            assigns.stream().map(a -> a.subject().getNormalizedName()).distinct().collect(Collectors.joining(", ")),
                            "",
                            assigns.stream().map(a -> "P" + a.getPeriodIndex() + ":" + a.schoolClass().getDisplayName()).collect(Collectors.joining(", ")),
                            String.format("Teacher %s exceeds maximum continuous lecture limit (%d) with %d consecutive periods (P%d-P%d) on %s.",
                                    t.getCode(), maxCont, window, p, p + maxCont, d.getDisplayName()),
                            0,
                            new StructuredViolationInfo(
                                    assigns.stream().map(a -> a.schoolClass().getCanonicalName()).distinct().toList(),
                                    assigns.stream().map(a -> a.schoolClass().getDisplayName()).distinct().toList(),
                                    assigns.stream().map(a -> a.subject().getNormalizedName()).distinct().toList(),
                                    List.of(t.getCode()),
                                    List.of(d.getDisplayName()),
                                    assigns.stream().map(ScheduleAssignment::getPeriodIndex).sorted().distinct().toList()
                            )
                    ));
                }
            }
        }
        return vCount;
    }

    public static void exportReports(ScheduleValidationResult valResult, String outputDir) throws Exception {
        Files.createDirectories(Paths.get(outputDir));

        // 1. Detailed Violation Report CSV with exact location
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(outputDir + "/validation_report.csv"))) {
            bw.write("ConstraintID,ConstraintName,Severity,Day,Period,Class,Teacher,Subject,Resource,ConflictingAssignments,Reason,PenaltyScore\n");

            if (valResult.violations().isEmpty()) {
                bw.write("ALL,\"All Hard Constraints\",HARD,All Days,All Periods,All Classes,All Teachers,All Subjects,,\"None\",\"All active Hard Constraints passed with 0 violations across all scheduled time slots.\",0\n");
            } else {
                for (ViolationDetail v : valResult.violations()) {
                    bw.write(String.format("%s,\"%s\",%s,\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",\"%s\",%d\n",
                            escape(v.constraintId()),
                            escape(v.constraintName()),
                            escape(v.severity()),
                            escape(v.day()),
                            escape(v.period()),
                            escape(v.className()),
                            escape(v.teacher()),
                            escape(v.subject()),
                            escape(v.resource()),
                            escape(v.conflictingAssignments()),
                            escape(v.reason()),
                            v.penaltyScore()
                    ));
                }
            }
        }

        // 2. High-Level Validation Summary Report CSV
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(outputDir + "/quality_report.csv"))) {
            bw.write("Metric,Value,Status,Description\n");
            bw.write(String.format("HARD_CONSTRAINTS_PASS,%b,%s,\"Zero hard constraint violations required for validity\"\n",
                    valResult.allHardConstraintsPassed(), valResult.allHardConstraintsPassed() ? "PASS" : "FAIL"));
            bw.write(String.format("TOTAL_HARD_VIOLATIONS,%d,%s,\"Count of non-negotiable operational violations\"\n",
                    valResult.totalHardViolations(), valResult.totalHardViolations() == 0 ? "PERFECT" : "FAIL"));
            bw.write(String.format("TOTAL_SOFT_PENALTY,%d,OPTIMIZED,\"Internal weighted sum of soft constraint objectives\"\n",
                    valResult.totalSoftPenalty()));
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\"", "\"\"");
    }
}
