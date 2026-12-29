package com.sies.timetable.solver;

import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearArgument;
import com.google.ortools.sat.LinearExpr;
import com.google.ortools.sat.LinearExprBuilder;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;

import java.util.*;

/**
 * Builds and formulates all six Soft Constraints (S1–S6) as exact objective penalty
 * expressions in CP-SAT:
 * <ul>
 *   <li><b>S1:</b> Even Weekly Subject Distribution ({@code <= 1/day} if {@code K <= |D|}, {@code <= 2/day} if {@code K > |D|})</li>
 *   <li><b>S2:</b> Non-Consecutive Days for 2-Period Subjects ({@code K = 2})</li>
 *   <li><b>S3:</b> Spacing Between Repeated Subject Lectures ({@code K >= 3}, penalizes consecutive-day clusters exceeding balanced pigeonhole run length)</li>
 *   <li><b>S4:</b> Teacher Daily Workload Balance around rounded weekly mean</li>
 *   <li><b>S5:</b> Teacher Idle Gap Minimization (internal waiting gaps between first and last class per day)</li>
 *   <li><b>S6:</b> Class Academic Variety and Sequencing (penalizes {@code > 3} consecutive heavy quantitative/academic periods without a co-curricular, special, or linguistic break)</li>
 *   <li><b>S7:</b> Same-Subject Consecutive Periods (configurable OFF/SOFT/HARD; exempts practical/lab blocks)</li>
 *   <li><b>S8:</b> Language Subject Distribution (configurable via {@code subjects.linguistic}; avoids consecutive language periods &amp; clustering above daily soft threshold)</li>
 *   <li><b>S9:</b> General Weekly Subject Spread (encourages covering every active day when a non-lab subject has {@code K >= |D|} weekly periods)</li>
 * </ul>
 */
public class SoftConstraintBuilder {

    public static final int S6_MAX_CONSECUTIVE_HEAVY = 3;

    /**
     * Computes the sliding window length ({@code maxAllowedRun + 1}) for S3 repetition spacing.
     * Applies only for {@code periodCount >= 3} so S2 ({@code K = 2}) is never double-counted.
     *
     * @return consecutive-day window length triggering an S3 penalty, or {@code 0} when not applicable
     */
    public static int getS3WindowLength(int periodCount, int numDays) {
        if (numDays < 2 || periodCount <= 2) {
            return 0;
        }
        if (periodCount < numDays) {
            int maxAllowedRun = (int) Math.ceil((double) periodCount / (numDays - periodCount + 1));
            return maxAllowedRun + 1;
        }
        int remainder = periodCount % numDays;
        if (remainder >= 2) {
            int maxAllowedRun = (int) Math.ceil((double) remainder / (numDays - remainder + 1));
            return maxAllowedRun + 1;
        }
        return 0;
    }

    /**
     * Computes the daily period threshold flagged for S3 clustering ({@code 1} when {@code K < |D|},
     * or {@code floor(K / |D|) + 1} when {@code K > |D|} with remainder {@code >= 2}).
     */
    public static int getS3DayThreshold(int periodCount, int numDays) {
        if (numDays < 2 || periodCount <= 2) {
            return 0;
        }
        if (periodCount < numDays) {
            return 1;
        }
        int remainder = periodCount % numDays;
        if (remainder >= 2) {
            return (periodCount / numDays) + 1;
        }
        return 0;
    }

    public static LinearExpr buildObjective(
            CpModel model,
            IntVar[][][][] x,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        return buildObjective(model, x, null, recResult, config);
    }

    public static LinearExpr buildObjective(
            CpModel model,
            IntVar[][][][] x,
            IntVar[][][] sharedIsTeaching,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        int numClasses = recResult.classes().size();
        List<Day> days = config.getDays();
        int numDays = days.size();

        int wS1 = config.getWeight("S1", 100);
        int wS2 = config.getWeight("S2", 80);
        int wS3 = config.getWeight("S3", 50);
        int wS4 = config.getWeight("S4", 40);
        int wS5 = config.getWeight("S5", 30);
        int wS6 = config.getWeight("S6", 20);
        int wS7 = config.getWeight("S7", 70);
        int wS8 = config.getWeight("S8", 45);
        int wS9 = config.getWeight("S9", 35);

        boolean evalS1 = config.isSoftConstraintEnabled("S1") && wS1 > 0;
        boolean evalS2 = config.isSoftConstraintEnabled("S2") && wS2 > 0;
        boolean evalS3 = config.isSoftConstraintEnabled("S3") && wS3 > 0;
        boolean evalS4 = config.isSoftConstraintEnabled("S4") && wS4 > 0;
        boolean evalS5 = config.isSoftConstraintEnabled("S5") && wS5 > 0;
        boolean evalS6 = config.isSoftConstraintEnabled("S6") && wS6 > 0;
        boolean evalS7 = config.isSameSubjectConsecutiveSoft();
        boolean evalS8 = config.isSoftConstraintEnabled("S8") && wS8 > 0;
        boolean evalS9 = config.isSoftConstraintEnabled("S9") && wS9 > 0;

        LinearExprBuilder objective = LinearExpr.newBuilder();

        // Map allocations per class
        Map<Integer, List<TeachingAllocation>> classAllocMap = new HashMap<>();
        for (TeachingAllocation a : recResult.allocations()) {
            int cIdx = recResult.classes().indexOf(a.getSchoolClass());
            classAllocMap.computeIfAbsent(cIdx, k -> new ArrayList<>()).add(a);
        }

        // -------------------------------------------------------------
        // S1: Subject Lectures Evenly Distributed Throughout the Week
        // -------------------------------------------------------------
        if (evalS1) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    int k = a.getPeriodCount();
                    int targetMax = (k <= numDays) ? 1 : 2;
                    if (k <= targetMax) {
                        // Mathematically 0 <= dayLoad <= k <= targetMax in all feasible schedules (excess == 0)
                        continue;
                    }

                    for (int d = 0; d < numDays; d++) {
                        int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                        LinearExprBuilder daySum = LinearExpr.newBuilder();
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            daySum.add(x[c][d][p][aIdx]);
                        }
                        IntVar dayLoad = model.newIntVar(0, Math.max(1, numPeriodsForDay), "dayLoad_c" + c + "_a" + aIdx + "_d" + d);
                        model.addEquality(dayLoad, daySum.build());

                        IntVar excess = model.newIntVar(0, Math.max(1, numPeriodsForDay), "excess_c" + c + "_a" + aIdx + "_d" + d);
                        model.addMaxEquality(excess, new LinearArgument[]{
                                LinearExpr.constant(0),
                                LinearExpr.newBuilder().add(dayLoad).add(-targetMax).build()
                        });

                        objective.addTerm(excess, wS1);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S2: Non-Consecutive Days for 2-Period Subjects (K == 2)
        // -------------------------------------------------------------
        if (evalS2) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    if (a.getPeriodCount() == 2) {
                        IntVar[] hasDay = new IntVar[numDays];
                        for (int d = 0; d < numDays; d++) {
                            int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                            hasDay[d] = model.newBoolVar("hasDay_c" + c + "_a" + aIdx + "_d" + d);
                            LinearExprBuilder dSum = LinearExpr.newBuilder();
                            for (int p = 0; p < numPeriodsForDay; p++) {
                                dSum.add(x[c][d][p][aIdx]);
                            }
                            LinearExpr dayCount = dSum.build();
                            model.addGreaterOrEqual(dayCount, hasDay[d]);
                            if (numPeriodsForDay > 0) {
                                model.addLessOrEqual(dayCount, LinearExpr.term(hasDay[d], numPeriodsForDay));
                            }
                        }

                        for (int d = 0; d < numDays - 1; d++) {
                            IntVar adjacent = model.newBoolVar("adj_c" + c + "_a" + aIdx + "_d" + d);
                            model.addLessOrEqual(adjacent, hasDay[d]);
                            model.addLessOrEqual(adjacent, hasDay[d + 1]);
                            model.addGreaterOrEqual(
                                    LinearExpr.newBuilder().add(adjacent).add(1).build(),
                                    LinearExpr.newBuilder().add(hasDay[d]).add(hasDay[d + 1]).build()
                            );
                            objective.addTerm(adjacent, wS2);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S3: Spacing Between Repeated Subject Lectures (K >= 3)
        // -------------------------------------------------------------
        if (evalS3 && numDays >= 2) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    int k = a.getPeriodCount();
                    int windowLen = getS3WindowLength(k, numDays);
                    int threshold = getS3DayThreshold(k, numDays);
                    if (windowLen <= 0 || threshold <= 0 || windowLen > numDays) {
                        continue;
                    }

                    IntVar[] dayFlags = new IntVar[numDays];
                    for (int d = 0; d < numDays; d++) {
                        int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                        if (numPeriodsForDay < threshold) {
                            dayFlags[d] = model.newConstant(0);
                            continue;
                        }
                        LinearExprBuilder dSum = LinearExpr.newBuilder();
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            dSum.add(x[c][d][p][aIdx]);
                        }
                        LinearExpr dayCount = dSum.build();
                        IntVar flag = model.newBoolVar("s3flag_c" + c + "_a" + aIdx + "_d" + d);
                        model.addGreaterOrEqual(dayCount, LinearExpr.term(flag, threshold));
                        model.addLessOrEqual(
                                dayCount,
                                LinearExpr.newBuilder()
                                        .add(threshold - 1)
                                        .addTerm(flag, numPeriodsForDay - threshold + 1)
                                        .build()
                        );
                        dayFlags[d] = flag;
                    }

                    for (int d = 0; d <= numDays - windowLen; d++) {
                        IntVar cluster = model.newBoolVar("s3Clust_c" + c + "_a" + aIdx + "_d" + d);
                        LinearExprBuilder winSum = LinearExpr.newBuilder();
                        for (int offset = 0; offset < windowLen; offset++) {
                            model.addLessOrEqual(cluster, dayFlags[d + offset]);
                            winSum.add(dayFlags[d + offset]);
                        }
                        winSum.add(-(windowLen - 1));
                        model.addGreaterOrEqual(cluster, winSum.build());
                        objective.addTerm(cluster, wS3);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // Shared Teacher Index for S4 & S5
        // -------------------------------------------------------------
        Map<Teacher, List<int[]>> teacherAllocIndices = null;
        if ((evalS4 || evalS5) && sharedIsTeaching == null) {
            teacherAllocIndices = new HashMap<>();
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    teacherAllocIndices
                            .computeIfAbsent(allocs.get(aIdx).getTeacher(), key -> new ArrayList<>())
                            .add(new int[]{c, aIdx});
                }
            }
        }

        // -------------------------------------------------------------
        // S4: Teacher Daily Workload Balance
        // -------------------------------------------------------------
        if (evalS4) {
            List<Teacher> teachers = recResult.teachers();
            for (int tIdx = 0; tIdx < teachers.size(); tIdx++) {
                Teacher teacher = teachers.get(tIdx);
                int weeklyLoad = teacher.getTotalWorkload();
                if (weeklyLoad > numDays) {
                    int avgDaily = Math.round((float) weeklyLoad / Math.max(1, numDays));
                    List<int[]> tAllocs = (sharedIsTeaching == null)
                            ? teacherAllocIndices.getOrDefault(teacher, Collections.emptyList())
                            : null;

                    for (int d = 0; d < numDays; d++) {
                        int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                        LinearExprBuilder teacherDaySum = LinearExpr.newBuilder();
                        if (sharedIsTeaching != null) {
                            for (int p = 0; p < numPeriodsForDay; p++) {
                                teacherDaySum.add(sharedIsTeaching[tIdx][d][p]);
                            }
                        } else {
                            for (int[] ca : tAllocs) {
                                int c = ca[0];
                                int aIdx = ca[1];
                                for (int p = 0; p < numPeriodsForDay; p++) {
                                    teacherDaySum.add(x[c][d][p][aIdx]);
                                }
                            }
                        }

                        IntVar tDayLoad = model.newIntVar(0, Math.max(1, numPeriodsForDay), "tDayLoad_" + teacher.getCode() + "_d" + d);
                        model.addEquality(tDayLoad, teacherDaySum.build());

                        IntVar dev = model.newIntVar(0, Math.max(1, numPeriodsForDay), "dev_" + teacher.getCode() + "_d" + d);
                        model.addAbsEquality(dev, LinearExpr.newBuilder().add(tDayLoad).add(-avgDaily).build());

                        objective.addTerm(dev, wS4);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S5: Teacher Idle Gap Minimization (pure linear prefix/suffix clauses)
        // -------------------------------------------------------------
        if (evalS5) {
            List<Teacher> teachers = recResult.teachers();
            for (int tIdx = 0; tIdx < teachers.size(); tIdx++) {
                Teacher teacher = teachers.get(tIdx);
                if (teacher.getTotalWorkload() < 2) {
                    continue;
                }
                List<int[]> tAllocs = (sharedIsTeaching == null)
                        ? teacherAllocIndices.getOrDefault(teacher, Collections.emptyList())
                        : null;
                if (sharedIsTeaching == null && tAllocs.isEmpty()) {
                    continue;
                }
                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                    if (numPeriodsForDay < 3) {
                        continue;
                    }

                    IntVar[] u = new IntVar[numPeriodsForDay];
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        if (sharedIsTeaching != null) {
                            u[p] = sharedIsTeaching[tIdx][d][p];
                        } else {
                            IntVar uVar = model.newBoolVar("s5u_" + teacher.getCode() + "_d" + d + "_p" + (p + 1));
                            LinearExprBuilder slotBuilder = LinearExpr.newBuilder();
                            for (int[] ca : tAllocs) {
                                slotBuilder.add(x[ca[0]][d][p][ca[1]]);
                            }
                            model.addEquality(uVar, slotBuilder.build());
                            u[p] = uVar;
                        }
                    }

                    // Prefix activity OR-chain: hasBefore[p] == max_{q <= p} u[q] via pure linear clauses
                    IntVar[] hasBefore = new IntVar[numPeriodsForDay];
                    hasBefore[0] = u[0];
                    for (int p = 1; p <= numPeriodsForDay - 3; p++) {
                        IntVar hb = model.newBoolVar("s5hb_" + teacher.getCode() + "_d" + d + "_p" + (p + 1));
                        model.addGreaterOrEqual(hb, hasBefore[p - 1]);
                        model.addGreaterOrEqual(hb, u[p]);
                        model.addLessOrEqual(hb, LinearExpr.newBuilder().add(hasBefore[p - 1]).add(u[p]).build());
                        hasBefore[p] = hb;
                    }

                    // Suffix activity OR-chain: hasAfter[p] == max_{q >= p} u[q] via pure linear clauses
                    IntVar[] hasAfter = new IntVar[numPeriodsForDay];
                    hasAfter[numPeriodsForDay - 1] = u[numPeriodsForDay - 1];
                    for (int p = numPeriodsForDay - 2; p >= 2; p--) {
                        IntVar ha = model.newBoolVar("s5ha_" + teacher.getCode() + "_d" + d + "_p" + (p + 1));
                        model.addGreaterOrEqual(ha, hasAfter[p + 1]);
                        model.addGreaterOrEqual(ha, u[p]);
                        model.addLessOrEqual(ha, LinearExpr.newBuilder().add(hasAfter[p + 1]).add(u[p]).build());
                        hasAfter[p] = ha;
                    }

                    // Interior period p is an internal idle gap iff hasBefore[p-1] && hasAfter[p+1] && !u[p]
                    for (int p = 1; p <= numPeriodsForDay - 2; p++) {
                        IntVar gap = model.newBoolVar("s5Gap_" + teacher.getCode() + "_d" + d + "_p" + (p + 1));
                        model.addLessOrEqual(gap, hasBefore[p - 1]);
                        model.addLessOrEqual(gap, hasAfter[p + 1]);
                        model.addLessOrEqual(LinearExpr.newBuilder().add(gap).add(u[p]).build(), 1);
                        model.addGreaterOrEqual(
                                gap,
                                LinearExpr.newBuilder()
                                        .add(hasBefore[p - 1])
                                        .add(hasAfter[p + 1])
                                        .addTerm(u[p], -1)
                                        .add(-1)
                                        .build()
                        );
                        objective.addTerm(gap, wS5);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S6: Class Academic Variety & Sequencing (> 3 heavy runs)
        // -------------------------------------------------------------
        if (evalS6) {
            int runWindow = S6_MAX_CONSECUTIVE_HEAVY + 1; // 4 consecutive heavy academic periods
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                List<Integer> heavyAllocIndices = new ArrayList<>();
                int totalHeavyPeriods = 0;
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    TeachingAllocation a = allocs.get(aIdx);
                    if (config.isHeavyAcademicSubject(a.getSubject())) {
                        heavyAllocIndices.add(aIdx);
                        totalHeavyPeriods += a.getPeriodCount();
                    }
                }
                if (heavyAllocIndices.isEmpty() || totalHeavyPeriods < runWindow) {
                    continue;
                }

                for (int d = 0; d < numDays; d++) {
                    int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                    if (numPeriodsForDay < runWindow) {
                        continue;
                    }

                    IntVar[] heavySlot = new IntVar[numPeriodsForDay];
                    for (int p = 0; p < numPeriodsForDay; p++) {
                        heavySlot[p] = model.newBoolVar("s6h_c" + c + "_d" + d + "_p" + (p + 1));
                        LinearExprBuilder hSum = LinearExpr.newBuilder();
                        for (int aIdx : heavyAllocIndices) {
                            hSum.add(x[c][d][p][aIdx]);
                        }
                        model.addEquality(heavySlot[p], hSum.build());
                    }

                    for (int p = 0; p <= numPeriodsForDay - runWindow; p++) {
                        IntVar run4 = model.newBoolVar("s6Run4_c" + c + "_d" + d + "_p" + (p + 1));
                        LinearExprBuilder winSum = LinearExpr.newBuilder();
                        for (int offset = 0; offset < runWindow; offset++) {
                            model.addLessOrEqual(run4, heavySlot[p + offset]);
                            winSum.add(heavySlot[p + offset]);
                        }
                        winSum.add(-(runWindow - 1));
                        model.addGreaterOrEqual(run4, winSum.build());
                        objective.addTerm(run4, wS6);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S7 (SOFT mode): Avoid Same-Subject Consecutive Regular Periods
        // Practical/lab subjects are exempt. Recess separates sessions.
        // -------------------------------------------------------------
        if (evalS7) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                Map<String, List<Integer>> regularSubjectAllocs = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);

                for (Map.Entry<String, List<Integer>> entry : regularSubjectAllocs.entrySet()) {
                    List<Integer> subjIndices = entry.getValue();
                    int totalK = 0;
                    for (int aIdx : subjIndices) totalK += allocs.get(aIdx).getPeriodCount();
                    if (totalK < 2) continue;

                    String safeKey = entry.getKey().replaceAll("[^A-Z0-9]", "");
                    for (int d = 0; d < numDays; d++) {
                        Day day = days.get(d);
                        int numPeriodsForDay = config.getDailyPeriods(day);
                        if (numPeriodsForDay < 2) continue;
                        boolean hasRecess = config.isRecessEnabled(day);
                        int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                        IntVar[] hasSubj = new IntVar[numPeriodsForDay];
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            LinearExprBuilder sSum = LinearExpr.newBuilder();
                            for (int aIdx : subjIndices) sSum.add(x[c][d][p][aIdx]);
                            hasSubj[p] = model.newBoolVar("s7s_c" + c + "_" + safeKey + "_d" + d + "_p" + (p + 1));
                            model.addEquality(hasSubj[p], sSum.build());
                        }

                        for (int p = 0; p < numPeriodsForDay - 1; p++) {
                            if (hasRecess && recessP > 0 && (p + 1) == recessP) {
                                continue;
                            }
                            IntVar consec = model.newBoolVar("s7adj_c" + c + "_" + safeKey + "_d" + d + "_p" + (p + 1));
                            model.addLessOrEqual(consec, hasSubj[p]);
                            model.addLessOrEqual(consec, hasSubj[p + 1]);
                            model.addGreaterOrEqual(
                                    LinearExpr.newBuilder().add(consec).add(1).build(),
                                    LinearExpr.newBuilder().add(hasSubj[p]).add(hasSubj[p + 1]).build()
                            );
                            objective.addTerm(consec, wS7);
                        }
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S8: Language Subject Distribution (configurable via subjects.linguistic)
        // Avoids consecutive in-session language periods & daily clustering above soft threshold.
        // -------------------------------------------------------------
        if (evalS8) {
            boolean avoidConsecLang = config.isS8AvoidConsecutiveLanguages();
            int maxLangPerDaySoft = config.getS8MaxLanguagesPerDaySoft();

            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                List<Integer> langIndices = new ArrayList<>();
                int totalLangK = 0;
                for (int aIdx = 0; aIdx < allocs.size(); aIdx++) {
                    if (config.isLinguisticSubject(allocs.get(aIdx).getSubject())) {
                        langIndices.add(aIdx);
                        totalLangK += allocs.get(aIdx).getPeriodCount();
                    }
                }
                if (langIndices.isEmpty() || totalLangK < 2) continue;

                for (int d = 0; d < numDays; d++) {
                    Day day = days.get(d);
                    int numPeriodsForDay = config.getDailyPeriods(day);
                    boolean hasRecess = config.isRecessEnabled(day);
                    int recessP = hasRecess ? config.getRecessAfterPeriod(day) : 0;

                    if (avoidConsecLang && numPeriodsForDay >= 2) {
                        IntVar[] langSlot = new IntVar[numPeriodsForDay];
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            langSlot[p] = model.newBoolVar("s8l_c" + c + "_d" + d + "_p" + (p + 1));
                            LinearExprBuilder lSum = LinearExpr.newBuilder();
                            for (int aIdx : langIndices) lSum.add(x[c][d][p][aIdx]);
                            model.addEquality(langSlot[p], lSum.build());
                        }

                        for (int p = 0; p < numPeriodsForDay - 1; p++) {
                            if (hasRecess && recessP > 0 && (p + 1) == recessP) {
                                continue;
                            }
                            IntVar langAdj = model.newBoolVar("s8adj_c" + c + "_d" + d + "_p" + (p + 1));
                            model.addLessOrEqual(langAdj, langSlot[p]);
                            model.addLessOrEqual(langAdj, langSlot[p + 1]);
                            model.addGreaterOrEqual(
                                    LinearExpr.newBuilder().add(langAdj).add(1).build(),
                                    LinearExpr.newBuilder().add(langSlot[p]).add(langSlot[p + 1]).build()
                            );
                            objective.addTerm(langAdj, wS8);
                        }
                    }

                    if (totalLangK > maxLangPerDaySoft && numPeriodsForDay > maxLangPerDaySoft) {
                        LinearExprBuilder dayLangSum = LinearExpr.newBuilder();
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            for (int aIdx : langIndices) dayLangSum.add(x[c][d][p][aIdx]);
                        }
                        IntVar dayLangLoad = model.newIntVar(0, numPeriodsForDay, "s8load_c" + c + "_d" + d);
                        model.addEquality(dayLangLoad, dayLangSum.build());

                        IntVar langExcess = model.newIntVar(0, numPeriodsForDay, "s8exc_c" + c + "_d" + d);
                        model.addMaxEquality(langExcess, new LinearArgument[]{
                                LinearExpr.constant(0),
                                LinearExpr.newBuilder().add(dayLangLoad).add(-maxLangPerDaySoft).build()
                        });
                        objective.addTerm(langExcess, wS8);
                    }
                }
            }
        }

        // -------------------------------------------------------------
        // S9: General Weekly Subject Spread (full-week coverage when K >= numDays)
        // Penalizes empty days for any non-lab subject whose weekly allocation >= numDays.
        // -------------------------------------------------------------
        if (evalS9 && numDays >= 2) {
            for (int c = 0; c < numClasses; c++) {
                List<TeachingAllocation> allocs = classAllocMap.getOrDefault(c, Collections.emptyList());
                Map<String, List<Integer>> regularSubjectAllocs = HardConstraintBuilder.groupRegularSubjectAllocs(allocs, config);

                for (Map.Entry<String, List<Integer>> entry : regularSubjectAllocs.entrySet()) {
                    List<Integer> subjIndices = entry.getValue();
                    int totalK = 0;
                    for (int aIdx : subjIndices) totalK += allocs.get(aIdx).getPeriodCount();
                    if (totalK < numDays) continue;

                    String safeKey = entry.getKey().replaceAll("[^A-Z0-9]", "");
                    for (int d = 0; d < numDays; d++) {
                        int numPeriodsForDay = config.getDailyPeriods(days.get(d));
                        LinearExprBuilder dSum = LinearExpr.newBuilder();
                        for (int p = 0; p < numPeriodsForDay; p++) {
                            for (int aIdx : subjIndices) dSum.add(x[c][d][p][aIdx]);
                        }
                        IntVar missing = model.newBoolVar("s9miss_c" + c + "_" + safeKey + "_d" + d);
                        model.addGreaterOrEqual(LinearExpr.newBuilder().add(dSum.build()).add(missing).build(), 1);
                        objective.addTerm(missing, wS9);
                    }
                }
            }
        }

        return objective.build();
    }
}
