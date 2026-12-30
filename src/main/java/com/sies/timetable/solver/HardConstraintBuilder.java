package com.sies.timetable.solver;

import com.google.ortools.sat.BoolVar;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;

import java.util.*;

/**
 * Builds and enforces Hard Constraints (H1 through H13, plus S7 when configured as HARD) on the CP-SAT model.
 */
public class HardConstraintBuilder {

    /**
     * Tracks CP-SAT Boolean decision variables for standard-wide synchronized activities (H13).
     * Each entry maps (dayIdx, startPeriod1Based) -> shared BoolVar across all participating divisions.
     */
    public record SyncActivityVarEntry(
            SynchronizedActivity activity,
            List<SchoolClass> participatingClasses,
            int dayIdx,
            int startPeriod1Based,
            BoolVar var
    ) {}

    public record HardConstraintBuildResult(
            IntVar[][][] isTeaching,
            List<SyncActivityVarEntry> syncActivityVars
    ) {}

    public static void applyHardConstraints(
            CpModel model,
            IntVar[][][][] x, // [classIdx][dayIdx][periodIdx][allocIdx]
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        applyHardConstraintsWithTeacherVarsAndSync(model, x, recResult, config);
    }

    /**
     * Applies H1–H13 and returns the built {@code isTeaching[teacherIdx][dayIdx][periodIdx]} Boolean array
     * so downstream soft objectives (S4, S5) can reuse H4 teacher-slot variables without duplicating expressions.
     */
    public static IntVar[][][] applyHardConstraintsWithTeacherVars(
            CpModel model,
            IntVar[][][][] x, // [classIdx][dayIdx][periodIdx][allocIdx]
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        return applyHardConstraintsWithTeacherVarsAndSync(model, x, recResult, config).isTeaching();
    }

    /**
     * Applies H1–H13 (including standard-wide synchronized activity decision variables) and returns both
     * teacher-slot Boolean variables and synchronized-activity placement variables.
     */
    public static HardConstraintBuildResult applyHardConstraintsWithTeacherVarsAndSync(
            CpModel model,
            IntVar[][][][] x, // [classIdx][dayIdx][periodIdx][allocIdx]
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        int numClasses = recResult.classes().size();
        int numDays = config.getDays().size();

        // Map allocations per class
        Map<Integer, List<TeachingAllocation>> classAllocMap = new HashMap<>();
        for (TeachingAllocation a : recResult.allocations()) {
            int cIdx = recResult.classes().indexOf(a.getSchoolClass());
            classAllocMap.computeIfAbsent(cIdx, k -> new ArrayList<>()).add(a);
        }

        // -------------------------------------------------------------
        // H13 Decision Variables: Reusable Standard-Wide Synchronized Activities
        // Single shared BoolVar per (activity, day, startPeriod) across all participating divisions!
        // -------------------------------------------------------------
        List<SyncActivityVarEntry> syncEntries = new ArrayList<>();
        // Lookup: [c][d][p] -> list of SyncActivityVarEntry covering class c at slot (d, p)
        Map<String, List<SyncActivityVarEntry>> classSlotSyncMap = new HashMap<>();
        // Lookup: [d][p] + normalized facility -> list of SyncActivityVarEntry using that facility at (d, p)
        Map<String, List<SyncActivityVarEntry>> facilitySlotSyncMap = new HashMap<>();
        // Lookup: teacherCode + d + p -> list of DISTINCT SyncActivityVarEntry involving teacher at (d, p)
        Map<String, List<SyncActivityVarEntry>> teacherSlotSyncMap = new HashMap<>();
        Map<Integer, Integer> unlinkedSyncPeriodsByClass = new HashMap<>();
        // Linked H13 allocations (cIdx_aIdx) are scheduled solely by their shared y[act][d][startP] variable
        Set<String> linkedAllocKeys = new HashSet<>();

        List<SynchronizedActivity> mandatorySyncActs = config.getActiveMandatoryActivities();
        for (int actIdx = 0; actIdx < mandatorySyncActs.size(); actIdx++) {
            SynchronizedActivity act = mandatorySyncActs.get(actIdx);
            List<SchoolClass> parts = act.resolveParticipatingClasses(recResult.classes());
            if (parts.isEmpty()) {
                continue;
            }
            Set<Integer> partClassIndices = new LinkedHashSet<>();
            Set<String> refTeacherCodes = new LinkedHashSet<>();
            for (SchoolClass sc : parts) {
                int cIdx = recResult.classes().indexOf(sc);
                if (cIdx >= 0) {
                    partClassIndices.add(cIdx);
                    if (act.isLinkedToAllocation()) {
                        List<TeachingAllocation> cAllocs = classAllocMap.getOrDefault(cIdx, Collections.emptyList());
                        for (int aIdx = 0; aIdx < cAllocs.size(); aIdx++) {
                            TeachingAllocation ta = cAllocs.get(aIdx);
                            if (act.matchesAllocation(ta)) {
                                linkedAllocKeys.add(cIdx + "_" + aIdx);
                                if (ta.getTeacher() != null) {
                                    refTeacherCodes.add(ta.getTeacher().getCode().toUpperCase());
                                }
                            }
                        }
                        String overrideCode = act.resolveInstructorCodeForClass(sc);
                        if (overrideCode != null && !overrideCode.isBlank()) {
                            refTeacherCodes.add(overrideCode.toUpperCase());
                        }
                    } else {
                        unlinkedSyncPeriodsByClass.merge(cIdx, act.getTotalPeriodsPerDivision(), Integer::sum);
                    }
                }
            }
            if (!act.isLinkedToAllocation()) {
                refTeacherCodes.addAll(act.getAllReferencedInstructorCodes(parts));
            }
            String normFacility = act.getNormalizedFacility();
            int dur = act.getSessionDurationPeriods();

            List<int[]> validStarts = act.getValidStartSlots(config);
            LinearExprBuilder freqSum = LinearExpr.newBuilder();
            for (int[] ds : validStarts) {
                int d = ds[0];
                int startP1 = ds[1];
                BoolVar y = model.newBoolVar(String.format("sync_a%d_d%d_p%d", actIdx, d, startP1));
                SyncActivityVarEntry entry = new SyncActivityVarEntry(act, parts, d, startP1, y);
                syncEntries.add(entry);
                freqSum.add(y);

                for (int offset = 0; offset < dur; offset++) {
                    int pIdx = (startP1 - 1) + offset;
                    for (int cIdx : partClassIndices) {
                        classSlotSyncMap.computeIfAbsent(cIdx + "_" + d + "_" + pIdx, k -> new ArrayList<>()).add(entry);
                    }
                    if (normFacility != null) {
                        facilitySlotSyncMap.computeIfAbsent(normFacility + "|" + d + "|" + pIdx, k -> new ArrayList<>()).add(entry);
                    }
                    for (String tCode : refTeacherCodes) {
                        teacherSlotSyncMap.computeIfAbsent(tCode + "|" + d + "|" + pIdx, k -> new ArrayList<>()).add(entry);
                    }
                }
            }
            // Enforce exact weekly session frequency for this mandatory activity
            model.addEquality(freqSum.build(), act.getWeeklyFrequency());
        }

        // Prevent regular x variables from double-scheduling any allocation linked to an H13 synchronized activity
        for (String key : linkedAllocKeys) {
            String[] cp = key.split("_");
            int c = Integer.parseInt(cp[0]);
            int aIdx = Integer.parseInt(cp[1]);
            for (int d = 0; d < numDays; d++) {
                int pDay = config.getDailyPeriods(config.getDays().get(d));
                for (int p = 0; p < pDay; p++) {
                    model.addEquality(x[c][d][p][aIdx], 0);
                }
            }
        }

        // H13 Facility exclusivity (distinct activities sharing same facility cannot overlap)
        for (List<SyncActivityVarEntry> facList : facilitySlotSyncMap.values()) {
            if (facList.size() > 1) {
                LinearExprBuilder facSum = LinearExpr.newBuilder();
                for (SyncActivityVarEntry e : facList) facSum.add(e.var());
                model.addLessOrEqual(facSum.build(), 1);
            }
        }

        // -------------------------------------------------------------
        // H3: Class Slot Capacity & Spare Period Handling (includes H13 synchronized activities)
        // -------------------------------------------------------------
        for (int c = 0; c < numClasses; c++) {
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
            int totalRequiredForClass = allocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum()
                    + unlinkedSyncPeriodsByClass.getOrDefault(c, 0);
            int totalAvailableForClass = config.getTotalWeeklyPeriods();

            for (int d = 0; d < numDays; d++) {
                int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                for (int p = 0; p < numPeriodsForDay; p++) {
                    List<SyncActivityVarEntry> sEntries = classSlotSyncMap.get(c + "_" + d + "_" + p);
                    LinearExprBuilder slotSum = LinearExpr.newBuilder();
                    for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                        slotSum.add(x[c][d][p][aIdx]);
                    }
                    if (sEntries != null && !sEntries.isEmpty()) {
                        for (SyncActivityVarEntry se : sEntries) {
                            slotSum.add(se.var());
                        }
                    }
                    if (totalRequiredForClass >= totalAvailableForClass) {
                        model.addEquality(slotSum.build(), 1);
                    } else {
                        model.addLessOrEqual(slotSum.build(), 1);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H9: Exact Granular Allotment Fulfillment (Each atomic req = K)
        // -------------------------------------------------------------
        for (int c = 0; c < numClasses; c++) {
            List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
            for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                if (linkedAllocKeys.contains(c + "_" + aIdx)) {
                    // Fulfilled directly by the shared H13 synchronized activity decision variable y
                    continue;
                }
                TeachingAllocation a = allocs.get(aIdx);
                LinearExprBuilder allocSum = LinearExpr.newBuilder();
                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        allocSum.add(x[c][d][p][aIdx]);
                    }
                }
                model.addEquality(allocSum.build(), a.getPeriodCount());
            }
        }

        // -------------------------------------------------------------
        // H4 & H2: Single Class Per Teacher Slot + Continuous Lecture Limits
        // -------------------------------------------------------------
        int numTeachers = recResult.teachers().size();
        IntVar[][][] isTeaching = new IntVar[numTeachers][numDays][];

        for (int tIdx = 0; tIdx < numTeachers; tIdx++) {
            Teacher teacher = recResult.teachers().get(tIdx);
            for (int d = 0; d < numDays; d++) {
                int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                isTeaching[tIdx][d] = new IntVar[numPeriodsForDay];
                for (int p = 0; p < numPeriodsForDay; p++) {
                    isTeaching[tIdx][d][p] = model.newBoolVar("w_" + teacher.getCode() + "_d" + d + "_p" + p);
                    LinearExprBuilder teacherSum = LinearExpr.newBuilder();
                    for (int c = 0; c < numClasses; c++) {
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (allocs.get(aIdx).getTeacher().equals(teacher)) {
                                teacherSum.add(x[c][d][p][aIdx]);
                            }
                        }
                    }
                    // Include each distinct synchronized activity ONCE per teacher even if shared across multiple divisions
                    List<SyncActivityVarEntry> tSync = teacherSlotSyncMap.get(teacher.getCode().toUpperCase() + "|" + d + "|" + p);
                    if (tSync != null) {
                        for (SyncActivityVarEntry se : tSync) {
                            teacherSum.add(se.var());
                        }
                    }
                    // Enforce H4: teacher is in at most 1 class/combined activity, and link to boolean isTeaching variable
                    model.addEquality(isTeaching[tIdx][d][p], teacherSum.build());
                }
            }
        }

        // -------------------------------------------------------------
        // H2: Maximum Continuous Lectures Per Teacher
        // Enforce within each continuous session (partitioned by recess)
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H2")) {
            int baseMax = config.getH2MaxContinuousLectures();
            for (int tIdx = 0; tIdx < numTeachers; tIdx++) {
                Teacher teacher = recResult.teachers().get(tIdx);
                int maxCont = (teacher.getTotalWorkload() <= 30) ? baseMax : Math.max(baseMax, baseMax + 1);

                for (int d = 0; d < numDays; d++) {
                    Day day = config.getDays().get(d);
                    int numPeriodsForDay = config.getDailyPeriods(day);
                    boolean hasRecess = config.isRecessEnabled(day);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                    if (hasRecess && recessP > 0 && recessP < numPeriodsForDay) {
                        // Session 1: 0 .. recessP - 1
                        applyConsecutiveLimits(model, isTeaching[tIdx][d], 0, recessP, maxCont);

                        // Session 2: recessP .. numPeriodsForDay - 1
                        applyConsecutiveLimits(model, isTeaching[tIdx][d], recessP, numPeriodsForDay, maxCont);
                    } else {
                        // Single continuous session for entire day without recess
                        applyConsecutiveLimits(model, isTeaching[tIdx][d], 0, numPeriodsForDay, maxCont);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H1: Class Teacher First Period Allocation
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H1")) {
            for (int c = 0; c < numClasses; c++) {
                SchoolClass sc = recResult.classes().get(c);
                ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
                if (ctm != null && ctm.getClassTeacher() != null) {
                    Teacher ct = ctm.getClassTeacher();
                    List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());

                    List<Integer> ctAllocIndices = new ArrayList<>();
                    int totalCtPeriodsInClass = 0;
                    for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                        if (allocs.get(aIdx).getTeacher().equals(ct)) {
                            ctAllocIndices.add(aIdx);
                            totalCtPeriodsInClass += allocs.get(aIdx).getPeriodCount();
                        }
                    }

                    if (!ctAllocIndices.isEmpty()) {
                        int activeDaysWithP1 = 0;
                        LinearExprBuilder p1Sum = LinearExpr.newBuilder();
                        for (int d = 0; d < numDays; d++) {
                            int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                            if (numPeriodsForDay > 0) {
                                activeDaysWithP1++;
                                LinearExprBuilder dayP1Sum = LinearExpr.newBuilder();
                                for (int aIdx : ctAllocIndices) {
                                    p1Sum.add(x[c][d][0][aIdx]);
                                    dayP1Sum.add(x[c][d][0][aIdx]);
                                }
                                // At most 1 session of class teacher in Period 1 on any day d
                                model.addLessOrEqual(dayP1Sum.build(), 1);
                            }
                        }
                        int targetPeriod1Slots = Math.min(activeDaysWithP1, totalCtPeriodsInClass);
                        // Enforce class teacher fills min(activeDays, allocated periods) Period 1 slots
                        model.addEquality(p1Sum.build(), targetPeriod1Slots);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H5: Computer Lab Exclusivity (No Simultaneous Computer Classes)
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H5")) {
            int maxLab = config.getH5MaxConcurrentLabClasses();
            for (int d = 0; d < numDays; d++) {
                int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                for (int p = 0; p < numPeriodsForDay; p++) {
                    LinearExprBuilder labSum = LinearExpr.newBuilder();
                    for (int c = 0; c < numClasses; c++) {
                        List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (allocs.get(aIdx).isComputer()) {
                                labSum.add(x[c][d][p][aIdx]);
                            }
                        }
                    }
                    model.addLessOrEqual(labSum.build(), maxLab);
                }
            }
        }

        // -------------------------------------------------------------
        // H6: Physical Education Prohibited Period
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H6")) {
            int prohibitedPeriod = config.getH6ProhibitedPeriod();
            int prohibitedIdx = prohibitedPeriod - 1;
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (allocs.get(aIdx).isPhysicalEducation()) {
                        for (int d = 0; d < numDays; d++) {
                            if (config.getDailyPeriods(config.getDays().get(d)) > prohibitedIdx && prohibitedIdx >= 0) {
                                model.addEquality(x[c][d][prohibitedIdx][aIdx], 0);
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H7: Physical Education Prohibited Immediately After Recess
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H7")) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (allocs.get(aIdx).isPhysicalEducation()) {
                        for (int d = 0; d < numDays; d++) {
                            Day day = config.getDays().get(d);
                            if (config.isRecessEnabled(day)) {
                                int numPeriodsForDay = config.getDailyPeriods(day);
                                int recessP = config.getRecessAfterPeriod(day);
                                if (recessP > 0 && recessP < numPeriodsForDay) {
                                    model.addEquality(x[c][d][recessP][aIdx], 0);
                                }
                            }
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H8: Maximum Activity Periods Per Class Per Day
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H8")) {
            int maxAct = config.getH8MaxActivityPeriodsPerDay();
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                    LinearExprBuilder actSum = LinearExpr.newBuilder();
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                            if (allocs.get(aIdx).isActivity()) {
                                actSum.add(x[c][d][p][aIdx]);
                            }
                        }
                    }
                    model.addLessOrEqual(actSum.build(), maxAct);
                }
            }
        }

        // -------------------------------------------------------------
        // H10: P.E. & Computer Same-Day Partition Around Recess
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H10")) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                List<Integer> peIndices = new ArrayList<>();
                List<Integer> compIndices = new ArrayList<>();

                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (allocs.get(aIdx).isPhysicalEducation()) peIndices.add(aIdx);
                    if (allocs.get(aIdx).isComputer()) compIndices.add(aIdx);
                }

                if (!peIndices.isEmpty() && !compIndices.isEmpty()) {
                    for (int d = 0; d < numDays; d++) {
                        Day day = config.getDays().get(d);
                        int numPeriodsForDay = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                        if (hasRecess && recessP > 0 && recessP < numPeriodsForDay) {
                            LinearExprBuilder preSum = LinearExpr.newBuilder();
                            LinearExprBuilder postSum = LinearExpr.newBuilder();

                            for (int p = 0; p < recessP; p++) {
                                for (int aIdx : peIndices) preSum.add(x[c][d][p][aIdx]);
                                for (int aIdx : compIndices) preSum.add(x[c][d][p][aIdx]);
                            }

                            for (int p = recessP; p < numPeriodsForDay; p++) {
                                for (int aIdx : peIndices) postSum.add(x[c][d][p][aIdx]);
                                for (int aIdx : compIndices) postSum.add(x[c][d][p][aIdx]);
                            }

                            model.addLessOrEqual(preSum.build(), 1);
                            model.addLessOrEqual(postSum.build(), 1);
                        } else {
                            // Days without recess: at most one of PE or Computer on this day
                            LinearExprBuilder daySum = LinearExpr.newBuilder();
                            for (int p = 0; p < numPeriodsForDay; p++) {
                                for (int aIdx : peIndices) daySum.add(x[c][d][p][aIdx]);
                                for (int aIdx : compIndices) daySum.add(x[c][d][p][aIdx]);
                            }
                            model.addLessOrEqual(daySum.build(), 1);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H11: Separate Repeated Daily Regular Subject Lectures Using Recess
        // Practical/lab subjects are exempted so double practical blocks remain allowed.
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H11")) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                Map<String, List<Integer>> regularSubjectAllocs = groupRegularSubjectAllocs(allocs, config);

                for (List<Integer> subjIndices : regularSubjectAllocs.values()) {
                    for (int d = 0; d < numDays; d++) {
                        Day day = config.getDays().get(d);
                        int numPeriodsForDay = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                        if (hasRecess && recessP > 0 && recessP < numPeriodsForDay) {
                            LinearExprBuilder preSum = LinearExpr.newBuilder();
                            LinearExprBuilder postSum = LinearExpr.newBuilder();
                            for (int p = 0; p < recessP; p++) {
                                for (int aIdx : subjIndices) preSum.add(x[c][d][p][aIdx]);
                            }
                            for (int p = recessP; p < numPeriodsForDay; p++) {
                                for (int aIdx : subjIndices) postSum.add(x[c][d][p][aIdx]);
                            }
                            model.addLessOrEqual(preSum.build(), 1);
                            model.addLessOrEqual(postSum.build(), 1);
                        } else {
                            // No recess on this day: cannot separate repeated lectures across recess
                            LinearExprBuilder daySum = LinearExpr.newBuilder();
                            for (int p = 0; p < numPeriodsForDay; p++) {
                                for (int aIdx : subjIndices) daySum.add(x[c][d][p][aIdx]);
                            }
                            model.addLessOrEqual(daySum.build(), 1);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S7 (HARD mode): Block Consecutive Regular Lectures of the Same Subject
        // Practical/lab blocks are exempt. Recess separates sessions.
        // -------------------------------------------------------------
        if (config.isSameSubjectConsecutiveHard()) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                Map<String, List<Integer>> regularSubjectAllocs = groupRegularSubjectAllocs(allocs, config);

                for (List<Integer> subjIndices : regularSubjectAllocs.values()) {
                    for (int d = 0; d < numDays; d++) {
                        Day day = config.getDays().get(d);
                        int numPeriodsForDay = config.getDailyPeriods(day);
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                        for (int p = 0; p < numPeriodsForDay - 1; p++) {
                            // Do not treat periods across recess as consecutive
                            if (hasRecess && recessP > 0 && (p + 1) == recessP) {
                                continue;
                            }
                            LinearExprBuilder pairSum = LinearExpr.newBuilder();
                            for (int aIdx : subjIndices) {
                                pairSum.add(x[c][d][p][aIdx]);
                                pairSum.add(x[c][d][p + 1][aIdx]);
                            }
                            model.addLessOrEqual(pairSum.build(), 1);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // H12: Exact Daily Theory Subject Distribution
        // Per division & regular theory subject (practical/lab subjects exempt):
        //   1-5 weekly theory sessions -> max 1 per day
        //   6+  weekly theory sessions -> max 2 per day
        // Multiple allocations of the same subject in one division are aggregated.
        // -------------------------------------------------------------
        if (config.isHardConstraintEnabled("H12")) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                Map<String, List<Integer>> theorySubjectAllocs = groupRegularTheorySubjectAllocs(allocs, config);

                for (List<Integer> subjIndices : theorySubjectAllocs.values()) {
                    int weeklyK = 0;
                    for (int aIdx : subjIndices) {
                        weeklyK += allocs.get(aIdx).getPeriodCount();
                    }
                    if (weeklyK <= 0) continue;
                    int maxPerDay = (weeklyK <= 5) ? 1 : 2;
                    for (int d = 0; d < numDays; d++) {
                        int numPeriodsForDay = config.getDailyPeriods(config.getDays().get(d));
                        LinearExprBuilder daySum = LinearExpr.newBuilder();
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            for (int aIdx : subjIndices) {
                                daySum.add(x[c][d][p][aIdx]);
                            }
                        }
                        model.addLessOrEqual(daySum.build(), maxPerDay);
                    }
                }
            }
        }

        return new HardConstraintBuildResult(isTeaching, syncEntries);
    }

    static Map<String, List<Integer>> groupRegularTheorySubjectAllocs(List<TeachingAllocation> allocs, SchoolConfig config) {
        Map<String, List<Integer>> grouped = new LinkedHashMap<>();
        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
            TeachingAllocation alloc = allocs.get(aIdx);
            if (config.isAllocationLinkedToSyncActivity(alloc)) {
                continue;
            }
            Subject s = alloc.getSubject();
            if (!config.isRegularTheorySubject(s)) {
                continue;
            }
            String key = s.getNormalizedName().toUpperCase().trim();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(aIdx);
        }
        return grouped;
    }

    static Map<String, List<Integer>> groupRegularSubjectAllocs(List<TeachingAllocation> allocs, SchoolConfig config) {
        Map<String, List<Integer>> grouped = new LinkedHashMap<>();
        for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
            TeachingAllocation alloc = allocs.get(aIdx);
            if (config.isAllocationLinkedToSyncActivity(alloc)) {
                continue;
            }
            Subject s = alloc.getSubject();
            if (config.isPracticalOrLab(s)) {
                continue;
            }
            String key = s.getNormalizedName().toUpperCase().trim();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(aIdx);
        }
        return grouped;
    }

    private static void applyConsecutiveLimits(CpModel model, IntVar[] dayTeaching, int startIdx, int endIdx, int maxCont) {
        int length = endIdx - startIdx;
        int window = maxCont + 1;
        if (length >= window) {
            for (int s = startIdx; s <= endIdx - window; s++) {
                LinearExprBuilder windowSum = LinearExpr.newBuilder();
                for (int k = 0; k < window; k++) {
                    windowSum.add(dayTeaching[s + k]);
                }
                model.addLessOrEqual(windowSum.build(), maxCont);
            }
        }
    }
}
