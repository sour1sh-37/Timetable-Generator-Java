package com.sies.timetable.service;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.validator.ScheduleValidator;

import java.util.*;

/**
 * Pure, read-only scheduling analytics engine that analyzes a generated or manually
 * edited Schedule against its ReconciliationResult, SchoolConfig, and ScheduleValidationResult.
 * Never mutates the schedule or invents unmeasured scores.
 */
public class ScheduleAnalyticsService {

    public record ObjectiveBreakdownItem(
            String id,
            String name,
            String implementationStatus,
            boolean activeInSolver,
            String status,
            int violationCount,
            int penaltyScore,
            String details,
            String definitionNote
    ) {}

    public record AnalyticsObservation(
            String category,
            String severity, // INFO, ADVISORY, WARNING
            String title,
            String description,
            String targetType, // SCHOOL, CLASS, TEACHER, SUBJECT
            String targetId
    ) {}

    public record SubjectShareItem(
            String subjectName,
            String category,
            boolean isLab,
            boolean isComputer,
            int requiredPeriods,
            int scheduledPeriods,
            String teacherCode,
            String teacherName,
            int distinctDaysCount,
            Map<String, Integer> dailyCounts
    ) {}

    public record ClassAnalyticsItem(
            String classId,
            String standardDivisionName,
            String displayName,
            int standard,
            String classTeacherCode,
            String classTeacherName,
            int totalAvailableSlots,
            int scheduledSlots,
            int freePeriods,
            double occupancyPercent,
            int corePeriods,
            int activityPeriods,
            int labPeriods,
            int specialPeriods,
            int computerLabSessions,
            int uniqueSubjectsCount,
            Map<String, Integer> dailyScheduledCounts,
            Map<String, Integer> dailyDistinctSubjectCounts,
            int maxSameSubjectConsecutivePeriods,
            int maxSameSubjectPeriodsInSingleDay,
            int sameDayRepeatedSubjectInstances,
            int maxAcademicStreakWithoutActivity,
            int s1PenaltyUnits,
            int s2PenaltyUnits,
            int s3PenaltyUnits,
            int s6PenaltyUnits,
            List<SubjectShareItem> subjectBreakdown,
            List<AnalyticsObservation> insights
    ) {}

    public record TeacherAnalyticsItem(
            String teacherCode,
            String teacherName,
            boolean isFreeTeacher,
            String classTeacherOf,
            int allottedWeeklyPeriods,
            int scheduledWeeklyPeriods,
            int totalAvailableSlotsPerWeek,
            double weeklyUtilizationPercent,
            double averageDailyLoad,
            int minDailyLoad,
            int maxDailyLoad,
            int dailyLoadSpread,
            int s4Deviations,
            int s4Penalty,
            Map<String, Integer> dailyLoads,
            int internalIdleGaps,
            int edgeFreePeriods,
            int totalFreePeriods,
            int maxConsecutivePeriodsObserved,
            int twoPeriodConsecutiveSessionCount,
            int distinctClassesCount,
            List<String> assignedClasses,
            List<String> subjectsTaught,
            Map<String, List<Integer>> freePeriodsByDay,
            int s1AttributedPenalty,
            int s2AttributedPenalty,
            int s5AttributedPenalty,
            List<AnalyticsObservation> insights
    ) {}

    public record SubjectAnalyticsItem(
            String subjectName,
            String category,
            boolean isLab,
            boolean isComputer,
            boolean isPhysicalEducation,
            int classesTaughtCount,
            int teachersAssignedCount,
            int totalRequiredPeriods,
            int totalScheduledPeriods,
            int preRecessCount,
            int postRecessCount,
            int noRecessDayCount,
            double preRecessSharePercent,
            Map<String, Integer> dayDistribution,
            Map<Integer, Integer> periodDistribution,
            int clusteredSameDayOccurrences,
            int twoPeriodConsecutiveDayCount
    ) {}

    public record LoadBucketItem(
            String label,
            int minPeriods,
            int maxPeriods,
            int teacherCount,
            List<String> teacherCodes
    ) {}

    public record TeacherWorkloadRankItem(
            String teacherCode,
            String teacherName,
            int scheduledPeriods,
            int internalIdleGaps,
            int maxDailyLoad,
            int s4Penalty,
            boolean isFreeTeacher
    ) {}

    public record SlotAvailabilitySummary(
            String day,
            int period,
            int assignedCount,
            int freeTeachersCount,
            List<String> freeTeacherCodes,
            List<String> reserveTeacherCodes
    ) {}

    public record WorkloadDistributionMetrics(
            int totalTeachers,
            int activeTeacherCount,
            int reserveTeacherCount,
            double averageActiveLoad,
            int minActiveLoad,
            int maxActiveLoad,
            double activeLoadStdDev,
            int totalInternalIdleGaps,
            int totalEdgeFreePeriods,
            int peakConcurrentLabUsage,
            int peakConcurrentPeUsage,
            List<LoadBucketItem> weeklyLoadHistogram,
            List<TeacherWorkloadRankItem> topLoadedTeachers,
            List<TeacherWorkloadRankItem> mostIdleGapTeachers,
            List<SlotAvailabilitySummary> slotAvailability
    ) {}

    public record SchoolOverviewMetrics(
            long revision,
            boolean isStale,
            boolean allHardConstraintsPassed,
            int totalHardViolations,
            int totalSoftPenalty,
            double qualityIndex,
            String outcomeClassification,
            int totalClasses,
            int totalTeachers,
            int activeTeachers,
            int reserveTeachers,
            int totalSubjects,
            int activeDaysCount,
            int weeklyConfiguredSlotsPerClass,
            int totalAvailableClassSlots,
            int totalScheduledSlots,
            int totalClassFreePeriods,
            double overallClassOccupancyPercent,
            int unscheduledAllocationCount,
            int totalUnscheduledPeriods,
            double averageTeacherWeeklyLoad,
            int minTeacherWeeklyLoad,
            int maxTeacherWeeklyLoad,
            double teacherLoadStdDev,
            int totalTeacherInternalIdleGaps,
            int totalTeacherEdgeFreePeriods,
            int maxTeacherConsecutiveRunObserved,
            int totalS1ConcentratedDays,
            int totalS2ConsecutiveTwoPeriodOccurrences,
            int totalS3ClusteredWindows,
            int totalS4ImbalancedTeacherDays,
            int totalS5IdleGaps,
            int totalS6HeavyAcademicRuns,
            List<ObjectiveBreakdownItem> objectiveBreakdown,
            List<AnalyticsObservation> observations
    ) {}

    public record AnalyticsBundle(
            long revision,
            boolean isStale,
            long computedTimestampMs,
            double computationDurationMs,
            SchoolOverviewMetrics overview,
            List<ClassAnalyticsItem> classes,
            List<TeacherAnalyticsItem> teachers,
            List<SubjectAnalyticsItem> subjects,
            WorkloadDistributionMetrics workload
    ) {}

    public static AnalyticsBundle analyze(
            long revision,
            boolean isStale,
            TimetableService.GenerationResult genResult
    ) {
        if (genResult == null || !genResult.isSuccess() || genResult.schedule() == null
                || genResult.reconciliationResult() == null || genResult.config() == null) {
            return null;
        }

        long startNs = System.nanoTime();
        Schedule schedule = genResult.schedule();
        AllocationReconciler.ReconciliationResult recResult = genResult.reconciliationResult();
        SchoolConfig config = genResult.config();
        ScheduleValidator.ScheduleValidationResult valResult = genResult.validationResult();
        if (valResult == null) {
            valResult = ScheduleValidator.validate(schedule, recResult, config, Collections.emptyList());
        }

        List<Day> days = config.getDays() != null ? config.getDays() : Collections.emptyList();
        int weeklySlotsPerClass = 0;
        for (Day d : days) {
            weeklySlotsPerClass += Math.max(0, config.getDailyPeriods(d));
        }

        Map<TeachingAllocation, Integer> scheduledByAllocId = new IdentityHashMap<>();
        for (ScheduleAssignment sa : schedule.getAssignments()) {
            if (sa.allocation() != null) {
                scheduledByAllocId.merge(sa.allocation(), 1, Integer::sum);
            }
        }

        int unscheduledAllocationCount = 0;
        int totalUnscheduledPeriods = 0;
        for (TeachingAllocation a : recResult.allocations()) {
            int got = scheduledByAllocId.getOrDefault(a, 0);
            if (got < a.getPeriodCount()) {
                unscheduledAllocationCount++;
                totalUnscheduledPeriods += (a.getPeriodCount() - got);
            }
        }

        // Pre-index validation penalty contributions
        Map<String, Integer> s1PenaltyByClass = new HashMap<>();
        Map<String, Integer> s2PenaltyByClass = new HashMap<>();
        Map<String, Integer> s3PenaltyByClass = new HashMap<>();
        Map<String, Integer> s6PenaltyByClass = new HashMap<>();
        Map<String, Integer> s1PenaltyByTeacher = new HashMap<>();
        Map<String, Integer> s2PenaltyByTeacher = new HashMap<>();
        Map<String, Integer> s4PenaltyByTeacher = new HashMap<>();
        Map<String, Integer> s4DevsByTeacher = new HashMap<>();
        Map<String, Integer> s5PenaltyByTeacher = new HashMap<>();

        for (ScheduleValidator.ViolationDetail v : valResult.getSoftViolations()) {
            if ("S1".equals(v.constraintId())) {
                if (v.className() != null) s1PenaltyByClass.merge(v.className(), v.penaltyScore(), Integer::sum);
                if (v.teacher() != null) s1PenaltyByTeacher.merge(v.teacher(), v.penaltyScore(), Integer::sum);
            } else if ("S2".equals(v.constraintId())) {
                if (v.className() != null) s2PenaltyByClass.merge(v.className(), v.penaltyScore(), Integer::sum);
                if (v.teacher() != null) s2PenaltyByTeacher.merge(v.teacher(), v.penaltyScore(), Integer::sum);
            } else if ("S3".equals(v.constraintId())) {
                if (v.className() != null) s3PenaltyByClass.merge(v.className(), v.penaltyScore(), Integer::sum);
            } else if ("S4".equals(v.constraintId())) {
                if (v.teacher() != null) {
                    s4PenaltyByTeacher.merge(v.teacher(), v.penaltyScore(), Integer::sum);
                    int wS4 = Math.max(1, config.getWeight("S4", 40));
                    s4DevsByTeacher.merge(v.teacher(), v.penaltyScore() / wS4, Integer::sum);
                }
            } else if ("S5".equals(v.constraintId())) {
                if (v.teacher() != null) s5PenaltyByTeacher.merge(v.teacher(), v.penaltyScore(), Integer::sum);
            } else if ("S6".equals(v.constraintId())) {
                if (v.className() != null) s6PenaltyByClass.merge(v.className(), v.penaltyScore(), Integer::sum);
            }
        }

        List<ClassAnalyticsItem> classItems = computeClassAnalytics(
                schedule, recResult, config, days, weeklySlotsPerClass,
                s1PenaltyByClass, s2PenaltyByClass, s3PenaltyByClass, s6PenaltyByClass
        );
        List<TeacherAnalyticsItem> teacherItems = computeTeacherAnalytics(
                schedule, recResult, config, days, weeklySlotsPerClass,
                s1PenaltyByTeacher, s2PenaltyByTeacher, s4PenaltyByTeacher, s4DevsByTeacher, s5PenaltyByTeacher
        );
        List<SubjectAnalyticsItem> subjectItems = computeSubjectAnalytics(
                schedule, recResult, config, days, valResult
        );
        WorkloadDistributionMetrics workload = computeWorkloadDistribution(
                schedule, recResult, config, days, teacherItems
        );
        SchoolOverviewMetrics overview = computeOverview(
                revision, isStale, genResult, valResult, recResult, days, weeklySlotsPerClass,
                unscheduledAllocationCount, totalUnscheduledPeriods, classItems, teacherItems, workload
        );

        double durationMs = Math.round(((System.nanoTime() - startNs) / 1_000_000.0) * 100.0) / 100.0;
        return new AnalyticsBundle(
                revision,
                isStale,
                System.currentTimeMillis(),
                durationMs,
                overview,
                classItems,
                teacherItems,
                subjectItems,
                workload
        );
    }

    private static List<ClassAnalyticsItem> computeClassAnalytics(
            Schedule schedule,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<Day> days,
            int weeklySlotsPerClass,
            Map<String, Integer> s1PenaltyByClass,
            Map<String, Integer> s2PenaltyByClass,
            Map<String, Integer> s3PenaltyByClass,
            Map<String, Integer> s6PenaltyByClass
    ) {
        List<ClassAnalyticsItem> result = new ArrayList<>(recResult.classes().size());
        for (SchoolClass sc : recResult.classes()) {
            ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
            String ctCode = (ctm != null && ctm.getClassTeacher() != null) ? ctm.getClassTeacher().getCode() : null;
            String ctName = (ctm != null && ctm.getClassTeacher() != null) ? ctm.getClassTeacher().getFullName() : "Unassigned";

            List<ScheduleAssignment> classAssigns = schedule.getAssignmentsForClass(sc);
            int scheduledSlots = classAssigns.size();
            int freePeriods = Math.max(0, weeklySlotsPerClass - scheduledSlots);
            double occupancyPct = weeklySlotsPerClass > 0 ? round2((scheduledSlots * 100.0) / weeklySlotsPerClass) : 0.0;

            int core = 0, act = 0, lab = 0, spec = 0, compLab = 0;
            Set<String> uniqueSubjects = new LinkedHashSet<>();
            for (ScheduleAssignment sa : classAssigns) {
                Subject subj = sa.subject();
                uniqueSubjects.add(subj.getNormalizedName());
                SubjectCategory cat = subj.getCategory();
                if (cat == SubjectCategory.ACTIVITY) act++;
                else if (cat == SubjectCategory.LAB) lab++;
                else if (cat == SubjectCategory.SPECIAL_CURRICULAR) spec++;
                else core++;
                if (subj.isComputer() || subj.isRequiresLab()) compLab++;
            }

            Map<String, Integer> dailyScheduled = new LinkedHashMap<>();
            Map<String, Integer> dailyDistinctSubjects = new LinkedHashMap<>();
            int maxConsecSameSubj = 0;
            int maxSameSubjInDay = 0;
            int repeatedDayInstances = 0;
            int maxAcademicStreak = 0;

            for (Day d : days) {
                int pDay = config.getDailyPeriods(d);
                boolean hasRecess = config.isRecessEnabled(d);
                int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;

                List<ScheduleAssignment> dAssigns = schedule.getAssignmentsForClassAndDay(sc, d);
                dailyScheduled.put(d.name(), dAssigns.size());

                Map<String, Integer> daySubjCounts = new HashMap<>();
                Map<Integer, ScheduleAssignment> slotAssign = new HashMap<>();
                for (ScheduleAssignment sa : dAssigns) {
                    daySubjCounts.merge(sa.subject().getNormalizedName(), 1, Integer::sum);
                    slotAssign.put(sa.getPeriodIndex(), sa);
                }
                dailyDistinctSubjects.put(d.name(), daySubjCounts.size());
                for (int cnt : daySubjCounts.values()) {
                    if (cnt > maxSameSubjInDay) maxSameSubjInDay = cnt;
                    if (cnt > 1) repeatedDayInstances++;
                }

                // Track consecutive same-subject within half-day sessions + academic streak across periods
                int sessionSubjStreak = 0;
                String prevSubj = null;
                int academicStreak = 0;

                for (int p = 1; p <= pDay; p++) {
                    if (hasRecess && p == recessP + 1) {
                        sessionSubjStreak = 0;
                        prevSubj = null;
                    }
                    ScheduleAssignment sa = slotAssign.get(p);
                    if (sa == null) {
                        sessionSubjStreak = 0;
                        prevSubj = null;
                        academicStreak = 0;
                        continue;
                    }
                    String sName = sa.subject().getNormalizedName();
                    if (sName.equals(prevSubj)) {
                        sessionSubjStreak++;
                    } else {
                        sessionSubjStreak = 1;
                        prevSubj = sName;
                    }
                    if (sessionSubjStreak > maxConsecSameSubj) {
                        maxConsecSameSubj = sessionSubjStreak;
                    }

                    if (sa.subject().getCategory() == SubjectCategory.CORE_ACADEMIC
                            || sa.subject().getCategory() == SubjectCategory.LAB) {
                        academicStreak++;
                        if (academicStreak > maxAcademicStreak) {
                            maxAcademicStreak = academicStreak;
                        }
                    } else {
                        academicStreak = 0;
                    }
                }
            }

            Map<TeachingAllocation, Map<Day, Integer>> allocDayCounts = new IdentityHashMap<>();
            for (ScheduleAssignment sa : classAssigns) {
                if (sa.allocation() != null) {
                    allocDayCounts
                            .computeIfAbsent(sa.allocation(), k -> new EnumMap<>(Day.class))
                            .merge(sa.getDay(), 1, Integer::sum);
                }
            }

            List<TeachingAllocation> cAllocs = recResult.allocations().stream()
                    .filter(a -> sc.equals(a.getSchoolClass()))
                    .sorted(Comparator.comparing(a -> a.getSubject().getNormalizedName()))
                    .toList();

            List<SubjectShareItem> shares = new ArrayList<>(cAllocs.size());
            for (TeachingAllocation a : cAllocs) {
                Map<Day, Integer> perDay = allocDayCounts.getOrDefault(a, Collections.emptyMap());
                Map<String, Integer> dCounts = new LinkedHashMap<>();
                int distinctDays = 0;
                int allocScheduled = 0;
                for (Day d : days) {
                    int cnt = perDay.getOrDefault(d, 0);
                    dCounts.put(d.name(), cnt);
                    allocScheduled += cnt;
                    if (cnt > 0) distinctDays++;
                }
                shares.add(new SubjectShareItem(
                        a.getSubject().getNormalizedName(),
                        a.getSubject().getCategory().name(),
                        a.getSubject().isRequiresLab(),
                        a.getSubject().isComputer(),
                        a.getPeriodCount(),
                        allocScheduled,
                        a.getTeacher() != null ? a.getTeacher().getCode() : "",
                        a.getTeacher() != null ? a.getTeacher().getFullName() : "",
                        distinctDays,
                        dCounts
                ));
            }

            int s1Pen = s1PenaltyByClass.getOrDefault(sc.getDisplayName(), 0);
            int s2Pen = s2PenaltyByClass.getOrDefault(sc.getDisplayName(), 0);
            int s3Pen = s3PenaltyByClass.getOrDefault(sc.getDisplayName(), 0);
            int s6Pen = s6PenaltyByClass.getOrDefault(sc.getDisplayName(), 0);

            List<AnalyticsObservation> insights = new ArrayList<>();
            if (freePeriods > 0) {
                insights.add(new AnalyticsObservation(
                        "CLASS_CAPACITY", "INFO", "Unfilled Weekly Class Slots",
                        String.format("Class %s has %d free period(s) out of %d configured weekly slots (%.1f%% occupied).",
                                sc.getDisplayName(), freePeriods, weeklySlotsPerClass, occupancyPct),
                        "CLASS", sc.getCanonicalName()
                ));
            }
            if (maxConsecSameSubj >= 2) {
                insights.add(new AnalyticsObservation(
                        "SUBJECT_CONSECUTIVE", "ADVISORY", "Back-to-Back Same Subject Block",
                        String.format("Class %s has up to %d consecutive period(s) of the same subject within a half-day session.",
                                sc.getDisplayName(), maxConsecSameSubj),
                        "CLASS", sc.getCanonicalName()
                ));
            }
            if (s1Pen > 0 || s2Pen > 0 || s3Pen > 0 || s6Pen > 0) {
                insights.add(new AnalyticsObservation(
                        "SOFT_OBJECTIVES", "ADVISORY", "Evaluated Soft Objective Penalties",
                        String.format("Class %s carries S1=%d, S2=%d, S3=%d, S6=%d soft penalty units.",
                                sc.getDisplayName(), s1Pen, s2Pen, s3Pen, s6Pen),
                        "CLASS", sc.getCanonicalName()
                ));
            }

            result.add(new ClassAnalyticsItem(
                    sc.getCanonicalName(), sc.getStandardDivisionName(), sc.getDisplayName(), sc.getStandard(),
                    ctCode, ctName,
                    weeklySlotsPerClass, scheduledSlots, freePeriods, occupancyPct,
                    core, act, lab, spec, compLab, uniqueSubjects.size(),
                    dailyScheduled, dailyDistinctSubjects,
                    maxConsecSameSubj, maxSameSubjInDay, repeatedDayInstances, maxAcademicStreak,
                    s1Pen, s2Pen, s3Pen, s6Pen, shares, insights
            ));
        }
        return result;
    }

    private static List<TeacherAnalyticsItem> computeTeacherAnalytics(
            Schedule schedule,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<Day> days,
            int weeklySlotsPerClass,
            Map<String, Integer> s1PenaltyByTeacher,
            Map<String, Integer> s2PenaltyByTeacher,
            Map<String, Integer> s4PenaltyByTeacher,
            Map<String, Integer> s4DevsByTeacher,
            Map<String, Integer> s5PenaltyByTeacher
    ) {
        Map<Teacher, String> ctOfMap = new HashMap<>();
        for (ClassTeacherMapping ctm : recResult.classTeacherMappings().values()) {
            if (ctm.getClassTeacher() != null && ctm.getSchoolClass() != null) {
                ctOfMap.putIfAbsent(ctm.getClassTeacher(), ctm.getSchoolClass().getDisplayName());
            }
        }

        List<TeacherAnalyticsItem> result = new ArrayList<>(recResult.teachers().size());
        for (Teacher t : recResult.teachers()) {
            List<ScheduleAssignment> tAssigns = schedule.getAssignmentsForTeacher(t);
            int scheduledWeekly = tAssigns.size();
            double utilization = weeklySlotsPerClass > 0 ? round2((scheduledWeekly * 100.0) / weeklySlotsPerClass) : 0.0;
            double avgDaily = !days.isEmpty() ? round2((double) scheduledWeekly / days.size()) : 0.0;

            Map<String, Integer> dailyLoads = new LinkedHashMap<>();
            Map<String, List<Integer>> freePeriodsByDay = new LinkedHashMap<>();
            int minDaily = Integer.MAX_VALUE;
            int maxDaily = 0;
            int internalIdleGaps = 0;
            int edgeFreePeriods = 0;
            int maxConsecObserved = 0;
            int twoPeriodSessions = 0;

            for (Day d : days) {
                int pDay = config.getDailyPeriods(d);
                boolean hasRecess = config.isRecessEnabled(d);
                int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;

                List<ScheduleAssignment> dAssigns = schedule.getAssignmentsForTeacherAndDay(t, d);
                int dLoad = dAssigns.size();
                dailyLoads.put(d.name(), dLoad);
                if (dLoad < minDaily) minDaily = dLoad;
                if (dLoad > maxDaily) maxDaily = dLoad;

                Set<Integer> busyPeriods = new HashSet<>();
                for (ScheduleAssignment sa : dAssigns) {
                    busyPeriods.add(sa.getPeriodIndex());
                }

                List<Integer> freeList = new ArrayList<>();
                int firstP = Integer.MAX_VALUE;
                int lastP = 0;
                for (int p = 1; p <= pDay; p++) {
                    if (busyPeriods.contains(p)) {
                        if (p < firstP) firstP = p;
                        if (p > lastP) lastP = p;
                    } else {
                        freeList.add(p);
                    }
                }
                freePeriodsByDay.put(d.name(), freeList);

                if (dLoad == 0) {
                    edgeFreePeriods += pDay;
                } else {
                    int span = (lastP - firstP + 1);
                    int gapsToday = Math.max(0, span - dLoad);
                    internalIdleGaps += gapsToday;
                    edgeFreePeriods += Math.max(0, pDay - span);
                }

                // Measure continuous sessions respecting H2 recess boundary
                int[] sessionBounds = (hasRecess && recessP > 0 && recessP < pDay)
                        ? new int[]{1, recessP, recessP + 1, pDay}
                        : new int[]{1, pDay};

                for (int b = 0; b < sessionBounds.length; b += 2) {
                    int sStart = sessionBounds[b];
                    int sEnd = sessionBounds[b + 1];
                    int streak = 0;
                    for (int p = sStart; p <= sEnd; p++) {
                        if (busyPeriods.contains(p)) {
                            streak++;
                            if (streak > maxConsecObserved) maxConsecObserved = streak;
                        } else {
                            if (streak == 2) twoPeriodSessions++;
                            streak = 0;
                        }
                    }
                    if (streak == 2) twoPeriodSessions++;
                }
            }

            if (days.isEmpty()) {
                minDaily = 0;
            }
            int spread = Math.max(0, maxDaily - minDaily);
            int totalFree = Math.max(0, weeklySlotsPerClass - scheduledWeekly);

            List<String> assignedClasses = tAssigns.stream()
                    .map(sa -> sa.schoolClass().getDisplayName())
                    .distinct()
                    .sorted()
                    .toList();
            List<String> subjectsTaught = tAssigns.stream()
                    .map(sa -> sa.subject().getNormalizedName())
                    .distinct()
                    .sorted()
                    .toList();

            String formattedKey = t.getFullName() + " (" + t.getCode() + ")";
            int s1Pen = s1PenaltyByTeacher.getOrDefault(formattedKey, 0);
            int s2Pen = s2PenaltyByTeacher.getOrDefault(formattedKey, 0);
            int s4Pen = s4PenaltyByTeacher.getOrDefault(formattedKey, 0);
            int s4Devs = s4DevsByTeacher.getOrDefault(formattedKey, 0);
            int s5Pen = s5PenaltyByTeacher.getOrDefault(formattedKey, 0);
            boolean s5Active = config.isSoftConstraintEnabled("S5") && config.getWeight("S5", 30) > 0;

            List<AnalyticsObservation> insights = new ArrayList<>();
            if (scheduledWeekly == 0 || t.isFreeTeacher()) {
                insights.add(new AnalyticsObservation(
                        "RESERVE_TEACHER", "INFO", "Reserve / Zero-Load Faculty",
                        String.format("%s (%s) has %d scheduled periods and is fully available for substitution coverage.",
                                t.getFullName(), t.getCode(), scheduledWeekly),
                        "TEACHER", t.getCode()
                ));
            } else {
                if (scheduledWeekly >= 30) {
                    insights.add(new AnalyticsObservation(
                            "HIGH_LOAD", "ADVISORY", "High Weekly Teaching Load",
                            String.format("%s is scheduled for %d periods/week (%.1f%% of weekly slots; peak %d/day).",
                                    t.getCode(), scheduledWeekly, utilization, maxDaily),
                            "TEACHER", t.getCode()
                    ));
                }
                if (internalIdleGaps >= 6 || s5Pen > 0) {
                    insights.add(new AnalyticsObservation(
                            "IDLE_GAPS", "ADVISORY", "Internal Waiting Gaps",
                            String.format("%s has %d internal idle gap period(s) between first and last classes (edge free: %d; S5 gap %s, penalty: %d).",
                                    t.getCode(), internalIdleGaps, edgeFreePeriods, s5Active ? "active" : "paused", s5Pen),
                            "TEACHER", t.getCode()
                    ));
                }
                if (s4Pen > 0) {
                    insights.add(new AnalyticsObservation(
                            "WORKLOAD_BALANCE", "ADVISORY", "S4 Daily Workload Variance",
                            String.format("%s has %d daily deviation unit(s) from mean %.1f/day (S4 penalty: %d).",
                                    t.getCode(), s4Devs, avgDaily, s4Pen),
                            "TEACHER", t.getCode()
                    ));
                }
            }

            result.add(new TeacherAnalyticsItem(
                    t.getCode(), t.getFullName(), t.isFreeTeacher(),
                    ctOfMap.get(t),
                    t.getTotalWorkload(), scheduledWeekly, weeklySlotsPerClass, utilization,
                    avgDaily, minDaily, maxDaily, spread,
                    s4Devs, s4Pen, dailyLoads,
                    internalIdleGaps, edgeFreePeriods, totalFree,
                    maxConsecObserved, twoPeriodSessions,
                    assignedClasses.size(), assignedClasses, subjectsTaught, freePeriodsByDay,
                    s1Pen, s2Pen, s5Pen, insights
            ));
        }
        return result;
    }

    private static List<SubjectAnalyticsItem> computeSubjectAnalytics(
            Schedule schedule,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<Day> days,
            ScheduleValidator.ScheduleValidationResult valResult
    ) {
        Map<String, Integer> s2CountBySubject = new HashMap<>();
        for (ScheduleValidator.ViolationDetail v : valResult.getSoftViolations()) {
            if ("S2".equals(v.constraintId()) && v.subject() != null) {
                s2CountBySubject.merge(v.subject(), 1, Integer::sum);
            }
        }

        Map<Subject, List<TeachingAllocation>> allocsBySubject = new HashMap<>();
        for (TeachingAllocation a : recResult.allocations()) {
            if (a.getSubject() != null) {
                allocsBySubject.computeIfAbsent(a.getSubject(), k -> new ArrayList<>()).add(a);
            }
        }
        Map<Subject, List<ScheduleAssignment>> assignsBySubject = new HashMap<>();
        for (ScheduleAssignment sa : schedule.getAssignments()) {
            if (sa.subject() != null) {
                assignsBySubject.computeIfAbsent(sa.subject(), k -> new ArrayList<>()).add(sa);
            }
        }

        List<SubjectAnalyticsItem> result = new ArrayList<>(recResult.subjects().size());
        for (Subject s : recResult.subjects()) {
            List<TeachingAllocation> sAllocs = allocsBySubject.getOrDefault(s, Collections.emptyList());

            int reqTotal = sAllocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum();
            int classesCount = (int) sAllocs.stream().map(TeachingAllocation::getSchoolClass).distinct().count();
            int teachersCount = (int) sAllocs.stream().map(TeachingAllocation::getTeacher).filter(Objects::nonNull).distinct().count();

            List<ScheduleAssignment> sAssigns = assignsBySubject.getOrDefault(s, Collections.emptyList());

            int scheduledTotal = sAssigns.size();
            int preRecess = 0;
            int postRecess = 0;
            int noRecessDay = 0;

            Map<String, Integer> dayDist = new LinkedHashMap<>();
            for (Day d : days) dayDist.put(d.name(), 0);
            Map<Integer, Integer> periodDist = new TreeMap<>();
            Map<String, Integer> classDayFreq = new HashMap<>();

            for (ScheduleAssignment sa : sAssigns) {
                Day d = sa.getDay();
                int p = sa.getPeriodIndex();
                dayDist.merge(d.name(), 1, Integer::sum);
                periodDist.merge(p, 1, Integer::sum);
                classDayFreq.merge(sa.schoolClass().getCanonicalName() + "|" + d.name(), 1, Integer::sum);

                if (config.isRecessEnabled(d)) {
                    int recessP = config.getRecessAfterPeriod(d);
                    if (p <= recessP) preRecess++;
                    else postRecess++;
                } else {
                    noRecessDay++;
                }
            }

            int clusteredSameDay = (int) classDayFreq.values().stream().filter(c -> c >= 2).count();
            double preRecessPct = (preRecess + postRecess) > 0
                    ? round2((preRecess * 100.0) / (preRecess + postRecess))
                    : (scheduledTotal > 0 ? 100.0 : 0.0);

            result.add(new SubjectAnalyticsItem(
                    s.getNormalizedName(),
                    s.getCategory().name(),
                    s.isRequiresLab(),
                    s.isComputer(),
                    s.isPhysicalEducation(),
                    classesCount,
                    teachersCount,
                    reqTotal,
                    scheduledTotal,
                    preRecess,
                    postRecess,
                    noRecessDay,
                    preRecessPct,
                    dayDist,
                    periodDist,
                    clusteredSameDay,
                    s2CountBySubject.getOrDefault(s.getNormalizedName(), 0)
            ));
        }
        return result;
    }

    private static WorkloadDistributionMetrics computeWorkloadDistribution(
            Schedule schedule,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<Day> days,
            List<TeacherAnalyticsItem> teacherItems
    ) {
        List<TeacherAnalyticsItem> activeList = teacherItems.stream()
                .filter(t -> t.scheduledWeeklyPeriods() > 0)
                .toList();
        int reserveCount = teacherItems.size() - activeList.size();

        double avg = 0.0;
        int min = 0;
        int max = 0;
        double stdDev = 0.0;
        if (!activeList.isEmpty()) {
            IntSummaryStatistics stats = activeList.stream()
                    .mapToInt(TeacherAnalyticsItem::scheduledWeeklyPeriods)
                    .summaryStatistics();
            avg = round2(stats.getAverage());
            min = stats.getMin();
            max = stats.getMax();
            double sumSq = 0.0;
            for (TeacherAnalyticsItem t : activeList) {
                double diff = t.scheduledWeeklyPeriods() - stats.getAverage();
                sumSq += diff * diff;
            }
            stdDev = round2(Math.sqrt(sumSq / activeList.size()));
        }

        int totalInternalGaps = teacherItems.stream().mapToInt(TeacherAnalyticsItem::internalIdleGaps).sum();
        int totalEdgeFree = teacherItems.stream().mapToInt(TeacherAnalyticsItem::edgeFreePeriods).sum();

        int peakLab = 0;
        int peakPe = 0;
        List<SlotAvailabilitySummary> slotAvailability = new ArrayList<>();
        Map<String, TeacherAnalyticsItem> teacherMap = new LinkedHashMap<>();
        for (TeacherAnalyticsItem ti : teacherItems) teacherMap.put(ti.teacherCode(), ti);

        for (Day d : days) {
            int pDay = config.getDailyPeriods(d);
            for (int p = 1; p <= pDay; p++) {
                Period period = config.getPeriods().get(p);
                List<ScheduleAssignment> atSlot = (period != null)
                        ? schedule.getAssignmentsAtSlot(new TimeSlot(d, period))
                        : Collections.emptyList();

                int labCount = (int) atSlot.stream().filter(sa -> sa.subject().isComputer() || sa.subject().isRequiresLab()).count();
                int peCount = (int) atSlot.stream().filter(sa -> sa.subject().isPhysicalEducation()).count();
                if (labCount > peakLab) peakLab = labCount;
                if (peCount > peakPe) peakPe = peCount;

                Set<String> busyCodes = new HashSet<>();
                for (ScheduleAssignment sa : atSlot) {
                    busyCodes.add(sa.teacher().getCode());
                }

                List<String> freeCodes = new ArrayList<>();
                List<String> reserveCodes = new ArrayList<>();
                for (TeacherAnalyticsItem ti : teacherItems) {
                    if (!busyCodes.contains(ti.teacherCode())) {
                        freeCodes.add(ti.teacherCode());
                        if (ti.isFreeTeacher() || ti.scheduledWeeklyPeriods() == 0) {
                            reserveCodes.add(ti.teacherCode());
                        }
                    }
                }
                slotAvailability.add(new SlotAvailabilitySummary(
                        d.name(), p, busyCodes.size(), freeCodes.size(), freeCodes, reserveCodes
                ));
            }
        }

        List<LoadBucketItem> buckets = List.of(
                buildBucket("0 (Reserve)", 0, 0, teacherItems),
                buildBucket("1–15 Periods", 1, 15, teacherItems),
                buildBucket("16–24 Periods", 16, 24, teacherItems),
                buildBucket("25–30 Periods", 25, 30, teacherItems),
                buildBucket("31+ Periods", 31, 999, teacherItems)
        );

        List<TeacherWorkloadRankItem> topLoaded = teacherItems.stream()
                .sorted(Comparator.comparingInt(TeacherAnalyticsItem::scheduledWeeklyPeriods).reversed()
                        .thenComparing(TeacherAnalyticsItem::teacherCode))
                .limit(10)
                .map(ScheduleAnalyticsService::toRankItem)
                .toList();

        List<TeacherWorkloadRankItem> topGaps = teacherItems.stream()
                .filter(t -> t.scheduledWeeklyPeriods() > 0)
                .sorted(Comparator.comparingInt(TeacherAnalyticsItem::internalIdleGaps).reversed()
                        .thenComparing(TeacherAnalyticsItem::teacherCode))
                .limit(10)
                .map(ScheduleAnalyticsService::toRankItem)
                .toList();

        return new WorkloadDistributionMetrics(
                teacherItems.size(), activeList.size(), reserveCount,
                avg, min, max, stdDev,
                totalInternalGaps, totalEdgeFree,
                peakLab, peakPe,
                buckets, topLoaded, topGaps, slotAvailability
        );
    }

    private static LoadBucketItem buildBucket(String label, int min, int max, List<TeacherAnalyticsItem> teachers) {
        List<String> codes = teachers.stream()
                .filter(t -> t.scheduledWeeklyPeriods() >= min && t.scheduledWeeklyPeriods() <= max)
                .map(TeacherAnalyticsItem::teacherCode)
                .toList();
        return new LoadBucketItem(label, min, max, codes.size(), codes);
    }

    private static TeacherWorkloadRankItem toRankItem(TeacherAnalyticsItem t) {
        return new TeacherWorkloadRankItem(
                t.teacherCode(), t.teacherName(), t.scheduledWeeklyPeriods(),
                t.internalIdleGaps(), t.maxDailyLoad(), t.s4Penalty(), t.isFreeTeacher()
        );
    }

    private static SchoolOverviewMetrics computeOverview(
            long revision,
            boolean isStale,
            TimetableService.GenerationResult genResult,
            ScheduleValidator.ScheduleValidationResult valResult,
            AllocationReconciler.ReconciliationResult recResult,
            List<Day> days,
            int weeklySlotsPerClass,
            int unscheduledAllocationCount,
            int totalUnscheduledPeriods,
            List<ClassAnalyticsItem> classItems,
            List<TeacherAnalyticsItem> teacherItems,
            WorkloadDistributionMetrics workload
    ) {
        int totalAvailSlots = classItems.stream().mapToInt(ClassAnalyticsItem::totalAvailableSlots).sum();
        int totalScheduledSlots = classItems.stream().mapToInt(ClassAnalyticsItem::scheduledSlots).sum();
        int totalFreeClassSlots = Math.max(0, totalAvailSlots - totalScheduledSlots);
        double occupancyPct = totalAvailSlots > 0 ? round2((totalScheduledSlots * 100.0) / totalAvailSlots) : 0.0;

        int maxConsecRun = teacherItems.stream()
                .mapToInt(TeacherAnalyticsItem::maxConsecutivePeriodsObserved)
                .max().orElse(0);

        List<ObjectiveBreakdownItem> objBreakdown = new ArrayList<>();
        int s1Count = 0, s2Count = 0, s3Count = 0, s4Count = 0, s5Count = 0, s6Count = 0;
        for (ScheduleValidator.ConstraintCheck chk : valResult.checks()) {
            if ("SOFT".equalsIgnoreCase(chk.type())) {
                objBreakdown.add(new ObjectiveBreakdownItem(
                        chk.constraintId(),
                        chk.name(),
                        chk.implementationStatus(),
                        chk.activeInSolver(),
                        chk.status(),
                        chk.violationCount(),
                        chk.penaltyScore(),
                        chk.details(),
                        chk.definitionNote()
                ));
                switch (chk.constraintId()) {
                    case "S1" -> s1Count = chk.violationCount();
                    case "S2" -> s2Count = chk.violationCount();
                    case "S3" -> s3Count = chk.violationCount();
                    case "S4" -> s4Count = chk.violationCount();
                    case "S5" -> s5Count = chk.violationCount();
                    case "S6" -> s6Count = chk.violationCount();
                }
            }
        }

        boolean s5Active = genResult.config().isSoftConstraintEnabled("S5") && genResult.config().getWeight("S5", 30) > 0;
        List<AnalyticsObservation> observations = new ArrayList<>();
        if (unscheduledAllocationCount > 0) {
            observations.add(new AnalyticsObservation(
                    "COVERAGE", "WARNING", "Unscheduled Allocation Deficit",
                    String.format("%d teaching allocation(s) have %d fewer period(s) scheduled than configured.",
                            unscheduledAllocationCount, totalUnscheduledPeriods),
                    "SCHOOL", "ALL"
            ));
        }
        if (totalFreeClassSlots > 0) {
            observations.add(new AnalyticsObservation(
                    "CAPACITY", "INFO", "Unfilled Class Grid Slots",
                    String.format("%d of %d weekly class periods remain free across classes (%.1f%% occupancy).",
                            totalFreeClassSlots, totalAvailSlots, occupancyPct),
                    "SCHOOL", "ALL"
            ));
        }
        if (s2Count > 0) {
            observations.add(new AnalyticsObservation(
                    "S2_SPACING", "ADVISORY", "Consecutive Days for 2-Period Subjects",
                    String.format("%d 2-period subject allocation(s) occur on adjacent days under active hard constraints.", s2Count),
                    "SCHOOL", "S2"
            ));
        }
        if (s3Count > 0) {
            observations.add(new AnalyticsObservation(
                    "S3_SPACING", "ADVISORY", "Repeated Lecture Day Clustering",
                    String.format("%d multi-period lecture cluster(s) occur across consecutive days under active rules (S3).", s3Count),
                    "SCHOOL", "S3"
            ));
        }
        if (s1Count > 0) {
            observations.add(new AnalyticsObservation(
                    "S1_CONCENTRATION", "ADVISORY", "Same-Day Subject Concentration",
                    String.format("%d excess daily subject period(s) exceed target daily spread under S1.", s1Count),
                    "SCHOOL", "S1"
            ));
        }
        if (workload.totalInternalIdleGaps() > 0) {
            observations.add(new AnalyticsObservation(
                    "TEACHER_GAPS", "INFO", "Internal Teacher Idle Windows Measured",
                    String.format("%d internal idle gap period(s) occur between active teachers' first and last classes (in addition to %d edge free slots). S5 idle gap minimization is %s.",
                            workload.totalInternalIdleGaps(), workload.totalEdgeFreePeriods(), s5Active ? "active" : "paused"),
                    "SCHOOL", "WORKLOAD"
            ));
        }
        if (s6Count > 0) {
            observations.add(new AnalyticsObservation(
                    "S6_VARIETY", "ADVISORY", "Heavy Academic Period Clustering",
                    String.format("%d window(s) of >3 consecutive heavy quantitative/science periods detected under S6.", s6Count),
                    "SCHOOL", "S6"
            ));
        }
        if (!valResult.allHardConstraintsPassed()) {
            observations.add(new AnalyticsObservation(
                    "HARD_VIOLATION", "WARNING", "Hard Constraint Violations Detected",
                    String.format("%d hard constraint violation(s) remain present in this schedule snapshot.", valResult.totalHardViolations()),
                    "SCHOOL", "HARD"
            ));
        }

        String outcomeCls = genResult.telemetry() != null
                ? genResult.telemetry().outcomeClassification()
                : (genResult.diagnosticsReport() != null ? genResult.diagnosticsReport().outcomeClassification() : null);

        return new SchoolOverviewMetrics(
                revision,
                isStale,
                valResult.allHardConstraintsPassed(),
                valResult.totalHardViolations(),
                valResult.totalSoftPenalty(),
                round2(valResult.overallQualityIndex()),
                outcomeCls,
                classItems.size(),
                teacherItems.size(),
                workload.activeTeacherCount(),
                workload.reserveTeacherCount(),
                recResult.subjects().size(),
                days.size(),
                weeklySlotsPerClass,
                totalAvailSlots,
                totalScheduledSlots,
                totalFreeClassSlots,
                occupancyPct,
                unscheduledAllocationCount,
                totalUnscheduledPeriods,
                workload.averageActiveLoad(),
                workload.minActiveLoad(),
                workload.maxActiveLoad(),
                workload.activeLoadStdDev(),
                workload.totalInternalIdleGaps(),
                workload.totalEdgeFreePeriods(),
                maxConsecRun,
                s1Count,
                s2Count,
                s3Count,
                s4Count,
                s5Count,
                s6Count,
                objBreakdown,
                observations
        );
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
