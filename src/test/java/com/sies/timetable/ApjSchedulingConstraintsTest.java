package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.Loader;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive verification suite for SIES Timetable Generator v1.4.3 APJ School scheduling constraints:
 * 1. Same-subject consecutive periods avoided (SOFT) and strictly blocked (HARD), while exempting practical/lab blocks.
 * 2. Two lectures of the same subject allowed on one day when separated by recess (H11).
 * 3. Recess position dynamically honored (never hardcoded period numbers).
 * 4. Language subject distribution driven purely by configuration (custom non-default language names, >1 language/day allowed).
 * 5. English (and any K=6 or general subject) distributed across 5-6 days from actual allocation data.
 * 6. Exact weekly allocations (H9) preserved across all subjects.
 * 7. Configurable working weekdays & Saturday period counts (e.g., Mon-Fri 9 periods, Sat 3 periods).
 * 8. Teacher and lab conflict prevention (H4, H5) intact alongside new rules.
 * 9. Impossible configurations rejected cleanly with meaningful pre-solve errors or HTTP 400.
 * 10. HTTP API roundtrip & v1.4.2 YAML backward-compatibility migration.
 */
public class ApjSchedulingConstraintsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ManualTimetableModel createBaseModel(
            Path tempDir,
            List<Day> days,
            Map<Day, Integer> dailyPeriods,
            Map<Day, Boolean> dailyRecessOn,
            Map<Day, Integer> dailyRecessPos
    ) {
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig buildSchoolConfig() {
                SchoolConfig cfg = super.buildSchoolConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(25);
                return cfg;
            }
        };
        model.setDays(days);
        model.setSyncWeekdayLectures(false);
        model.setSyncWeekdayRecess(false);
        model.setSyncSaturdayLectures(false);
        model.setSyncSaturdayRecess(false);
        int total = 0;
        for (Day d : Day.values()) {
            boolean active = days.contains(d);
            int p = active ? dailyPeriods.getOrDefault(d, 0) : 0;
            model.setDailyPeriod(d, p);
            model.setDailyRecessEnabled(d, active && dailyRecessOn.getOrDefault(d, false));
            if (active && dailyRecessPos.containsKey(d)) {
                model.setDailyRecessOverride(d, dailyRecessPos.get(d));
            }
            if (active) total += p;
        }
        model.setWeeklyRequiredPeriodsPerClass(total);
        model.setStandardRange(8, 8);
        model.setDivisionCount(8, 1);
        model.setLinguisticSubjects(Collections.emptyList());
        // Disable unrelated optional rules for isolated tests (keep H3, H4, H9, H11)
        for (String opt : List.of("H1", "H2", "H5", "H6", "H7", "H8", "H10", "H12")) {
            model.setHardConstraintEnabled(opt, false);
        }
        return model;
    }

    private static Map<Day, Integer> uniformPeriods(List<Day> days, int count) {
        Map<Day, Integer> m = new EnumMap<>(Day.class);
        for (Day d : days) m.put(d, count);
        return m;
    }

    private static Map<Day, Boolean> uniformBool(List<Day> days, boolean val) {
        Map<Day, Boolean> m = new EnumMap<>(Day.class);
        for (Day d : days) m.put(d, val);
        return m;
    }

    private static Map<Day, Integer> uniformInt(List<Day> days, int val) {
        Map<Day, Integer> m = new EnumMap<>(Day.class);
        for (Day d : days) m.put(d, val);
        return m;
    }

    @Test
    public void test1And2And3And4_SameSubjectConsecutiveAvoidedAndBlocked_RecessSplitDynamic_LabExempt(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();

        // Scenario A: 1 day, 4 periods, recess AFTER period 2 (dynamic position!)
        // Regular subject MATHS has 2 lectures; PHYSICS + CHEMISTRY 1 each.
        // H11 must place 1 MATHS in {P1,P2} and 1 MATHS in {P3,P4}.
        List<Day> oneDay = List.of(Day.MONDAY);
        ManualTimetableModel m1 = createBaseModel(
                tempDir, oneDay,
                uniformPeriods(oneDay, 4),
                uniformBool(oneDay, true),
                uniformInt(oneDay, 2)
        );
        SchoolClass c8a = m1.getGeneratedClasses().get(0);
        Subject maths = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject phy = new Subject("PHYSICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject chem = new Subject("CHEMISTRY", SubjectCategory.CORE_ACADEMIC, false);
        m1.addSubject(maths); m1.addSubject(phy); m1.addSubject(chem);

        var t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01");
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(maths, List.of(c8a), 2));
        var t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02");
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(phy, List.of(c8a), 1));
        var t3 = new ManualTimetableModel.ProfessorEntry("T3", "T03");
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(chem, List.of(c8a), 1));
        m1.addProfessor(t1); m1.addProfessor(t2); m1.addProfessor(t3);

        // With H11=true and S7=SOFT: 2 MATHS allowed on same day, strictly split around P2!
        m1.setHardConstraintEnabled("H11", true);
        m1.setS7ConsecutiveMode(SchoolConfig.S7_MODE_SOFT);
        m1.setSoftConstraintWeight("S7", 200);
        SchoolConfig cfg1 = m1.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec1 = m1.toReconciliationResult(cfg1);
        CpSatTimetableSolver.SolverResult r1 = CpSatTimetableSolver.solve(rec1, cfg1);
        ScheduleValidator.ScheduleValidationResult v1 = ScheduleValidator.validate(r1.schedule(), rec1, cfg1, List.of());
        assertTrue(v1.allHardConstraintsPassed(), "H11 must pass: " + v1.violations());
        List<Integer> mathsPeriods = r1.schedule().getAssignmentsForClassAndDay(c8a, Day.MONDAY).stream()
                .filter(a -> a.subject().equals(maths))
                .map(ScheduleAssignment::getPeriodIndex)
                .sorted()
                .toList();
        assertEquals(2, mathsPeriods.size(), "Two lectures of MATHS must be scheduled on same day");
        assertTrue(mathsPeriods.get(0) <= 2 && mathsPeriods.get(1) > 2,
                "Recess is after P2: one MATHS must be <=2 and one >2, got " + mathsPeriods);

        // Now dynamically shift recess to AFTER period 1 (still 4 periods -> {P1} | RECESS | {P2,P3,P4})!
        m1.setDailyRecessOverride(Day.MONDAY, 1);
        SchoolConfig cfg1b = m1.buildSchoolConfig();
        CpSatTimetableSolver.SolverResult r1b = CpSatTimetableSolver.solve(rec1, cfg1b);
        ScheduleValidator.ScheduleValidationResult v1b = ScheduleValidator.validate(r1b.schedule(), rec1, cfg1b, List.of());
        assertTrue(v1b.allHardConstraintsPassed());
        List<Integer> mathsPeriodsShifted = r1b.schedule().getAssignmentsForClassAndDay(c8a, Day.MONDAY).stream()
                .filter(a -> a.subject().equals(maths))
                .map(ScheduleAssignment::getPeriodIndex)
                .sorted()
                .toList();
        assertEquals(1, mathsPeriodsShifted.get(0),
                "With recess moved to after P1, first MATHS MUST be at P1, got " + mathsPeriodsShifted);
        assertTrue(mathsPeriodsShifted.get(1) >= 2,
                "Second MATHS MUST be after P1 recess, got " + mathsPeriodsShifted);

        // Scenario B: S7 SOFT avoids consecutive regular lectures even with H11 disabled; S7 HARD strictly blocks them
        m1.setDailyRecessEnabled(Day.MONDAY, false);
        m1.setHardConstraintEnabled("H11", false);
        m1.setS7ConsecutiveMode(SchoolConfig.S7_MODE_SOFT);
        m1.setSoftConstraintWeight("S7", 300);
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S8", "S9")) m1.setSoftConstraintEnabled(sid, false);
        SchoolConfig cfgSoft = m1.buildSchoolConfig();
        CpSatTimetableSolver.SolverResult rSoft = CpSatTimetableSolver.solve(rec1, cfgSoft);
        ScheduleValidator.ScheduleValidationResult vSoft = ScheduleValidator.validate(rSoft.schedule(), rec1, cfgSoft, List.of());
        assertEquals(0, vSoft.totalSoftPenalty(), "S7 SOFT must eliminate consecutive MATHS lectures when feasible");
        assertEquals(0, Math.round(rSoft.objectiveValue()));

        // Verify Validator detects a forced consecutive regular lecture in both SOFT and HARD modes
        Period p1 = cfgSoft.getPeriods().get(1), p2 = cfgSoft.getPeriods().get(2),
                p3 = cfgSoft.getPeriods().get(3), p4 = cfgSoft.getPeriods().get(4);
        TeachingAllocation aM = rec1.allocations().stream().filter(a -> a.getSubject().equals(maths)).findFirst().orElseThrow();
        TeachingAllocation aP = rec1.allocations().stream().filter(a -> a.getSubject().equals(phy)).findFirst().orElseThrow();
        TeachingAllocation aC = rec1.allocations().stream().filter(a -> a.getSubject().equals(chem)).findFirst().orElseThrow();
        Schedule badConsec = new Schedule(List.of(
                new ScheduleAssignment(c8a, new TimeSlot(Day.MONDAY, p1), aM.getTeacher(), maths, aM),
                new ScheduleAssignment(c8a, new TimeSlot(Day.MONDAY, p2), aM.getTeacher(), maths, aM),
                new ScheduleAssignment(c8a, new TimeSlot(Day.MONDAY, p3), aP.getTeacher(), phy, aP),
                new ScheduleAssignment(c8a, new TimeSlot(Day.MONDAY, p4), aC.getTeacher(), chem, aC)
        ));
        assertEquals(300, ScheduleValidator.validate(badConsec, rec1, cfgSoft, List.of()).totalSoftPenalty());

        m1.setS7ConsecutiveMode(SchoolConfig.S7_MODE_HARD);
        SchoolConfig cfgHard = m1.buildSchoolConfig();
        ScheduleValidator.ScheduleValidationResult vBadHard = ScheduleValidator.validate(badConsec, rec1, cfgHard, List.of());
        assertFalse(vBadHard.allHardConstraintsPassed());
        assertTrue(vBadHard.getHardViolations().stream().anyMatch(v -> "S7".equals(v.constraintId())),
                "S7 HARD must report hard violation for consecutive regular MATHS");

        // Scenario C: Legitimate 2-period practical/lab block MUST remain allowed even with H11=true & S7=HARD!
        ManualTimetableModel mLab = createBaseModel(
                tempDir, oneDay,
                uniformPeriods(oneDay, 3),
                uniformBool(oneDay, false),
                Map.of()
        );
        SchoolClass cLab = mLab.getGeneratedClasses().get(0);
        Subject physLab = new Subject("PHYSICS_LAB", "PHYSICS_LAB", SubjectCategory.LAB, true, false);
        Subject civics = new Subject("CIVICS", SubjectCategory.CORE_ACADEMIC, false);
        mLab.addSubject(physLab); mLab.addSubject(civics);
        var tLab = new ManualTimetableModel.ProfessorEntry("Lab Teacher", "TL1");
        tLab.addAllocation(new ManualTimetableModel.AllocationEntry(physLab, List.of(cLab), 2));
        var tCiv = new ManualTimetableModel.ProfessorEntry("Civ Teacher", "TC1");
        tCiv.addAllocation(new ManualTimetableModel.AllocationEntry(civics, List.of(cLab), 1));
        mLab.addProfessor(tLab); mLab.addProfessor(tCiv);
        mLab.setHardConstraintEnabled("H11", true);
        mLab.setS7ConsecutiveMode(SchoolConfig.S7_MODE_HARD);
        SchoolConfig cfgLab = mLab.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult recLab = mLab.toReconciliationResult(cfgLab);
        CpSatTimetableSolver.SolverResult rLab = CpSatTimetableSolver.solve(recLab, cfgLab);
        ScheduleValidator.ScheduleValidationResult vLab = ScheduleValidator.validate(rLab.schedule(), recLab, cfgLab, List.of());
        assertTrue(vLab.allHardConstraintsPassed(), "Lab practical block must NOT be blocked by H11 or S7 HARD: " + vLab.violations());
    }

    @Test
    public void test5_CustomConfiguredLanguagesDistribution_NoHardcodedNames(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // Use synthetic custom language names (ZERO overlap with English/Hindi/Marathi/Sanskrit)
        // 1 day, 4 periods, no recess: 2 custom languages ("KLINGON", "ELVISH") + 2 non-languages ("ASTRO", "BOTANY")
        // Verify S8 avoids putting KLINGON & ELVISH consecutively, while allowing BOTH on the same day (maxLanguagesPerDaySoft=2)!
        List<Day> oneDay = List.of(Day.MONDAY);
        ManualTimetableModel model = createBaseModel(
                tempDir, oneDay,
                uniformPeriods(oneDay, 4),
                uniformBool(oneDay, false),
                Map.of()
        );
        SchoolClass sc = model.getGeneratedClasses().get(0);
        Subject l1 = new Subject("KLINGON", "KLINGON", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject l2 = new Subject("ELVISH", "ELVISH", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject a1 = new Subject("ASTRO", SubjectCategory.CORE_ACADEMIC, false);
        Subject a2 = new Subject("BOTANY", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(l1); model.addSubject(l2); model.addSubject(a1); model.addSubject(a2);
        // Mark via config list ONLY (not hardcoded name and not Subject.linguistic boolean)
        model.setLinguisticSubjects(List.of("KLINGON", "ELVISH"));

        var t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01"); t1.addAllocation(new ManualTimetableModel.AllocationEntry(l1, List.of(sc), 1));
        var t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02"); t2.addAllocation(new ManualTimetableModel.AllocationEntry(l2, List.of(sc), 1));
        var t3 = new ManualTimetableModel.ProfessorEntry("T3", "T03"); t3.addAllocation(new ManualTimetableModel.AllocationEntry(a1, List.of(sc), 1));
        var t4 = new ManualTimetableModel.ProfessorEntry("T4", "T04"); t4.addAllocation(new ManualTimetableModel.AllocationEntry(a2, List.of(sc), 1));
        model.addProfessor(t1); model.addProfessor(t2); model.addProfessor(t3); model.addProfessor(t4);

        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S9")) model.setSoftConstraintEnabled(sid, false);
        model.setSoftConstraintEnabled("S8", true);
        model.setSoftConstraintWeight("S8", 120);
        model.setS8AvoidConsecutiveLanguages(true);
        model.setS8MaxLanguagesPerDaySoft(2); // Explicitly allows 2 languages on the same day!

        SchoolConfig cfg = model.buildSchoolConfig();
        assertTrue(cfg.isLinguisticSubject("KLINGON"));
        assertTrue(cfg.isLinguisticSubject("ELVISH"));
        assertFalse(cfg.isLinguisticSubject("ENGLISH"), "Default English must NOT be linguistic once explicitly replaced");

        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(solved.schedule(), rec, cfg, List.of());

        assertTrue(val.allHardConstraintsPassed());
        assertEquals(0, val.totalSoftPenalty(), "2 configured languages separated by another subject with max=2/day must yield S8=0");
        assertEquals(0, Math.round(solved.objectiveValue()));
        List<Integer> langPeriods = solved.schedule().getAssignmentsForClassAndDay(sc, Day.MONDAY).stream()
                .filter(a -> cfg.isLinguisticSubject(a.subject()))
                .map(ScheduleAssignment::getPeriodIndex)
                .sorted()
                .toList();
        assertEquals(2, langPeriods.size());
        assertTrue(Math.abs(langPeriods.get(1) - langPeriods.get(0)) >= 2,
                "Languages must not be consecutive, got periods " + langPeriods);

        // Changing maxLanguagesPerDaySoft=1 penalizes having 2 languages on the same day by exactly 1 * 120 = 120
        model.setS8MaxLanguagesPerDaySoft(1);
        SchoolConfig cfgStrict = model.buildSchoolConfig();
        ScheduleValidator.ScheduleValidationResult valStrict = ScheduleValidator.validate(solved.schedule(), rec, cfgStrict, List.of());
        assertEquals(120, valStrict.totalSoftPenalty(), "With maxLanguagesPerDaySoft=1, 2 languages on same day incur 1 * 120 = 120");
    }

    @Test
    public void test6And7And8And9_ApjFullWeekStructure_MonFri9_Sat3_English6_SampleExport(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();

        // Build realistic APJ School configuration: Mon-Fri 9 periods (recess after P5), Sat 3 periods (no recess) = 48 periods/week
        List<Day> apjDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY, Day.SATURDAY);
        Map<Day, Integer> dp = new EnumMap<>(Day.class);
        Map<Day, Boolean> recOn = new EnumMap<>(Day.class);
        Map<Day, Integer> recPos = new EnumMap<>(Day.class);
        for (Day d : apjDays) {
            boolean isSat = (d == Day.SATURDAY);
            dp.put(d, isSat ? 3 : 9);
            recOn.put(d, !isSat);
            recPos.put(d, isSat ? 1 : 5); // Recess after Period 5 on Mon-Fri!
        }

        ManualTimetableModel model = createBaseModel(tempDir, apjDays, dp, recOn, recPos);
        model.setSchoolStartTime("07:15");
        model.setSaturdayStartTime("07:30");
        model.setDefaultPeriodDuration(35);
        model.setRecessDuration(20);
        model.setStandardRange(8, 8);
        model.setDivisionCount(8, 2); // 8-A and 8-B sharing teachers + computer lab!
        model.setHardConstraintEnabled("H4", true);
        model.setHardConstraintEnabled("H5", true);
        model.setH5MaxConcurrentLabClasses(1);
        model.setHardConstraintEnabled("H11", true);
        model.setS7ConsecutiveMode(SchoolConfig.S7_MODE_HARD);
        model.setSoftConstraintEnabled("S8", true);
        model.setSoftConstraintWeight("S8", 300);
        model.setS8AvoidConsecutiveLanguages(true);
        model.setS8MaxLanguagesPerDaySoft(2);
        model.setSoftConstraintEnabled("S9", true);
        model.setSoftConstraintWeight("S9", 100);

        List<SchoolClass> classes = model.getGeneratedClasses();
        // Subjects summing strictly to 48 periods/week per class (including 6 English, 2-period practical block)
        Subject eng = new Subject("ENGLISH", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject hin = new Subject("HINDI", "HINDI", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject mar = new Subject("MARATHI", "MARATHI", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject soc = new Subject("SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);
        Subject compLab = new Subject("COMPUTER LAB", "COMPUTER LAB", SubjectCategory.LAB, true, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        Subject pe = new Subject("P.E.", SubjectCategory.ACTIVITY, false);
        model.setLinguisticSubjects(List.of("ENGLISH", "HINDI", "MARATHI"));
        for (Subject s : List.of(eng, hin, mar, math, sci, soc, compLab, art, pe)) model.addSubject(s);

        // Allocations per class: ENG 6 + HIN 4 + MAR 2 (=12 lang, exactly 2/day!) + MATHS 9 + SCI 9 + SOC 8 + COMP LAB 4 + ART 3 + PE 3 = 48
        addTeacher(model, "Mrs. English", "TE1", eng, classes, 6);
        addTeacher(model, "Mr. Hindi", "TH1", hin, classes, 4);
        addTeacher(model, "Mrs. Marathi", "TM1", mar, classes, 2);
        addTeacher(model, "Mr. Maths", "TMA", math, classes, 9);
        addTeacher(model, "Ms. Science", "TSC", sci, classes, 9);
        addTeacher(model, "Mr. Social", "TSS", soc, classes, 8);
        addTeacher(model, "Mrs. Lab", "TCL", compLab, classes, 4);
        addTeacher(model, "Ms. Art", "TAR", art, classes, 3);
        addTeacher(model, "Mr. PE", "TPE", pe, classes, 3);

        SchoolConfig cfg = model.buildSchoolConfig();
        assertEquals(48, cfg.getTotalWeeklyPeriods());
        assertEquals(9, cfg.getDailyPeriods(Day.MONDAY));
        assertEquals(3, cfg.getDailyPeriods(Day.SATURDAY));
        assertEquals(5, cfg.getRecessAfterPeriod(Day.MONDAY));
        assertFalse(cfg.isRecessEnabled(Day.SATURDAY));

        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        List<InputValidator.ValidationCheckResult> pre = InputValidator.validate(rec, cfg);
        assertTrue(pre.stream().noneMatch(c -> "FAIL".equals(c.status())),
                "Pre-solve checks must pass: " + pre.stream().filter(c -> "FAIL".equals(c.status())).toList());

        CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(solved.schedule(), rec, cfg, List.of());

        assertTrue(val.allHardConstraintsPassed(), "All H1-H11 + S7 HARD must pass: " + val.violations());
        assertEquals(0, val.totalHardViolations());
        assertEquals(val.totalSoftPenalty(), Math.round(solved.objectiveValue()),
                "Solver objective and ScheduleValidator penalty must match 1:1");

        // Verify English (6/week) distributed cleanly across 6 days (1/day) for BOTH classes
        for (SchoolClass sc : classes) {
            long engDays = apjDays.stream()
                    .filter(d -> solved.schedule().getAssignmentsForClassAndDay(sc, d).stream()
                            .anyMatch(a -> a.subject().equals(eng)))
                    .count();
            assertEquals(6, engDays, "English (6/week) must span all 6 days for " + sc.getDisplayName());
            assertEquals(48, solved.schedule().getAssignmentsForClass(sc).size(), "Exact weekly allocation preserved");
        }

        // Write formatted sample timetable artifact for release report verification BEFORE checking soft counts
        StringBuilder sb = new StringBuilder();
        sb.append("# APJ Sample Timetable Generated by v1.4.3 Solver\n");
        sb.append("Configuration: Mon-Fri 9 periods (recess after Period 5), Sat 3 periods (no recess) | 48 periods/week\n");
        sb.append("Constraints: H4, H5 (1 lab), H11 (recess separation), S7=HARD (labs exempt), S1-S6 + S8 (max 2 lang/day, no consec) + S9 active\n");
        sb.append(String.format("Solve Time: %.3fs | Status: %s | Hard Violations: %d | Soft Penalty: %d\n\n",
                solved.solveTimeSeconds(), solved.status(), val.totalHardViolations(), val.totalSoftPenalty()));

        for (SchoolClass sc : classes) {
            sb.append("## Class ").append(sc.getDisplayName()).append("\n");
            sb.append("| Day | P1 | P2 | P3 | P4 | P5 | RECESS | P6 | P7 | P8 | P9 |\n");
            sb.append("|---|---|---|---|---|---|---|---|---|---|---|\n");
            for (Day d : apjDays) {
                Map<Integer, ScheduleAssignment> byP = solved.schedule().getAssignmentsForClassAndDay(sc, d).stream()
                        .collect(Collectors.toMap(ScheduleAssignment::getPeriodIndex, a -> a));
                sb.append("| ").append(d.getDisplayName()).append(" |");
                for (int p = 1; p <= 5; p++) {
                    ScheduleAssignment sa = byP.get(p);
                    sb.append(" ").append(sa != null ? sa.subject().getNormalizedName() : "—").append(" |");
                }
                sb.append(d == Day.SATURDAY ? " (No Recess) |" : " **BREAK** |");
                for (int p = 6; p <= 9; p++) {
                    ScheduleAssignment sa = byP.get(p);
                    sb.append(" ").append(sa != null ? sa.subject().getNormalizedName() : "—").append(" |");
                }
                sb.append("\n");
            }
            sb.append("\n");
        }
        Path sampleOut = Path.of("target", "apj_sample_timetable.md");
        Files.createDirectories(sampleOut.getParent());
        Files.writeString(sampleOut, sb.toString(), StandardCharsets.UTF_8);

        // Verify 0 consecutive language periods, 0 daily language clustering (>2/day), 0 S7 violations,
        // and exact pigeonhole minimum for S9 (Sat has 3 slots: 2 languages + 1 of {MATHS,SCI,SOC} => 2 missing/class = 4 total).
        var s8Check = val.checks().stream().filter(c -> "S8".equals(c.constraintId())).findFirst().orElseThrow();
        var s9Check = val.checks().stream().filter(c -> "S9".equals(c.constraintId())).findFirst().orElseThrow();
        long s8Consec = val.getSoftViolations().stream()
                .filter(v -> "S8".equals(v.constraintId()) && "Consecutive Language Periods".equals(v.constraintName()))
                .count();
        assertEquals(0, val.checks().stream().filter(c -> "S7".equals(c.constraintId())).findFirst().orElseThrow().violationCount());
        assertEquals(0, s8Consec, "Zero consecutive language periods allowed in sample timetable");
        assertEquals(0, s8Check.violationCount(), "With 12 language periods / 6 days and S8=300, S8 must achieve 0");
        assertEquals(4, s9Check.violationCount(), "Exact pigeonhole minimum: 2 non-language K>=6 subjects missing per class on 3-period Saturday with 2 languages");

        // Also test 5-day week with English K=6 -> S9 + S1 spread across ALL 5 days (2,1,1,1,1) instead of (2,2,2,0,0)!
        List<Day> fiveDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        ManualTimetableModel m5 = createBaseModel(
                tempDir, fiveDays,
                uniformPeriods(fiveDays, 3),
                uniformBool(fiveDays, true),
                uniformInt(fiveDays, 2)
        );
        SchoolClass c5 = m5.getGeneratedClasses().get(0);
        Subject e5 = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject x5 = new Subject("HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        m5.addSubject(e5); m5.addSubject(x5);
        addTeacher(m5, "TE", "TE5", e5, List.of(c5), 6);
        addTeacher(m5, "TH", "TH5", x5, List.of(c5), 9);
        m5.setSoftConstraintEnabled("S9", true); m5.setSoftConstraintWeight("S9", 100);
        SchoolConfig cfg5 = m5.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec5 = m5.toReconciliationResult(cfg5);
        CpSatTimetableSolver.SolverResult r5 = CpSatTimetableSolver.solve(rec5, cfg5);
        long e5Days = fiveDays.stream()
                .filter(d -> r5.schedule().getAssignmentsForClassAndDay(c5, d).stream().anyMatch(a -> a.subject().equals(e5)))
                .count();
        assertEquals(5, e5Days, "On 5-day week with K=6, S9 must distribute English across all 5 days (2,1,1,1,1)");
    }

    @Test
    public void test12_ImpossibleConfigurationsAndHttpApiRoundtrip(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();

        // 1. Impossible H11: 2 days without recess, non-lab subject needs 3 periods -> InputValidator MUST FAIL with H11 error!
        List<Day> twoDays = List.of(Day.MONDAY, Day.TUESDAY);
        ManualTimetableModel badH11 = createBaseModel(
                tempDir, twoDays,
                uniformPeriods(twoDays, 2),
                uniformBool(twoDays, false),
                Map.of()
        );
        SchoolClass sc = badH11.getGeneratedClasses().get(0);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject hist = new Subject("HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        badH11.addSubject(math); badH11.addSubject(hist);
        addTeacher(badH11, "TM", "TM1", math, List.of(sc), 3);
        addTeacher(badH11, "TH", "TH1", hist, List.of(sc), 1);
        badH11.setHardConstraintEnabled("H11", true);

        SchoolConfig badCfg = badH11.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult badRec = badH11.toReconciliationResult(badCfg);
        List<InputValidator.ValidationCheckResult> badChecks = InputValidator.validate(badRec, badCfg);
        assertTrue(badChecks.stream().anyMatch(c -> "H11_Recess_Separation_Capacity".equals(c.category()) && "FAIL".equals(c.status())),
                "Impossible H11 config must return H11_Recess_Separation_Capacity FAIL, got: " + badChecks);

        // 2. Impossible S7 HARD: 1 day, 3 periods, non-lab subject needs 3 periods (max non-adjacent is 2) -> FAIL!
        List<Day> oneDay = List.of(Day.MONDAY);
        ManualTimetableModel badS7 = createBaseModel(
                tempDir, oneDay,
                uniformPeriods(oneDay, 3),
                uniformBool(oneDay, false),
                Map.of()
        );
        SchoolClass sc7 = badS7.getGeneratedClasses().get(0);
        Subject sOnly = new Subject("ALGEBRA", SubjectCategory.CORE_ACADEMIC, false);
        badS7.addSubject(sOnly);
        addTeacher(badS7, "TA", "TA1", sOnly, List.of(sc7), 3);
        badS7.setHardConstraintEnabled("H11", false);
        badS7.setS7ConsecutiveMode(SchoolConfig.S7_MODE_HARD);
        SchoolConfig badS7Cfg = badS7.buildSchoolConfig();
        List<InputValidator.ValidationCheckResult> badS7Checks = InputValidator.validate(badS7.toReconciliationResult(badS7Cfg), badS7Cfg);
        assertTrue(badS7Checks.stream().anyMatch(c -> "S7_Same_Subject_Adjacency_Capacity".equals(c.category()) && "FAIL".equals(c.status())),
                "Impossible S7 HARD config must return S7_Same_Subject_Adjacency_Capacity FAIL, got: " + badS7Checks);

        // 3. v1.4.2 legacy YAML loads cleanly with H11, S7 (SOFT), S8, S9 defaults
        Path legacy = tempDir.resolve("v142-config.yaml");
        Files.writeString(legacy, """
                school: {name: Old v1.4.2 School, academic_year: 2026-27}
                schedule:
                  days: [MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY]
                  periods_per_day: 8
                  recess_after_period: 4
                subjects:
                  core_academic: [MATHS, ENGLISH]
                  activity: [P.E.]
                  special_curricular: []
                  lab_resources: {COMPUTER: COMPUTER_LAB}
                constraints:
                  weights: {S1: 100, S2: 80, S3: 50, S4: 40, S5: 30, S6: 20}
                  hard_constraints:
                    H1: {enabled: true}
                    H3: {enabled: true}
                    H4: {enabled: true}
                    H9: {enabled: true}
                  soft_constraints:
                    S1: {enabled: true, weight: 100}
                """, StandardCharsets.UTF_8);
        SchoolConfig loadedLegacy = SchoolConfig.load(legacy.toString());
        assertTrue(loadedLegacy.isHardConstraintEnabled("H11"));
        assertEquals(SchoolConfig.S7_MODE_SOFT, loadedLegacy.getS7ConsecutiveMode());
        assertTrue(loadedLegacy.isSoftConstraintEnabled("S8"));
        assertEquals(2, loadedLegacy.getS8MaxLanguagesPerDaySoft());
        assertTrue(loadedLegacy.isSoftConstraintEnabled("S9"));

        // 4. HTTP /api/constraints roundtrip & bad-input 400 checks
        File tempCfgFile = tempDir.resolve("http-config.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(tempCfgFile);
        server.start();
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            String base = server.getBaseUrl();

            // Health reports 1.4.4
            var hResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals("1.4.5", MAPPER.readTree(hResp.body()).get("apiVersion").asText());

            // Reject invalid S7 mode
            var badModeResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"softConstraints\":{\"S7\":{\"mode\":\"MAYBE\"}}}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badModeResp.statusCode());

            // Reject invalid S8 maxLanguagesPerDaySoft
            var badS8Resp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"softConstraints\":{\"S8\":{\"maxLanguagesPerDaySoft\":0}}}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badS8Resp.statusCode());

            // Valid update persists H11, S7=HARD, S8 options, S9 weight
            String validBody = """
                    {
                      "hardConstraints": {"H11": {"enabled": false}},
                      "softConstraints": {
                        "S7": {"mode": "HARD", "weight": 90},
                        "S8": {"enabled": true, "weight": 55, "avoidConsecutiveLanguages": false, "maxLanguagesPerDaySoft": 3},
                        "S9": {"enabled": true, "weight": 60}
                      }
                    }
                    """;
            var okResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(validBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okResp.statusCode());
            JsonNode okJson = MAPPER.readTree(okResp.body()).get("constraints");
            assertFalse(okJson.get("hardConstraints").get("H11").get("enabled").asBoolean());
            assertEquals("HARD", okJson.get("softConstraints").get("S7").get("mode").asText());
            assertFalse(okJson.get("softConstraints").get("S8").get("avoidConsecutiveLanguages").asBoolean());
            assertEquals(3, okJson.get("softConstraints").get("S8").get("maxLanguagesPerDaySoft").asInt());
            assertEquals(60, okJson.get("softConstraints").get("S9").get("weight").asInt());

            // Verify persisted YAML reloads identically
            SchoolConfig reloaded = SchoolConfig.load(tempCfgFile.getAbsolutePath());
            assertFalse(reloaded.isHardConstraintEnabled("H11"));
            assertEquals(SchoolConfig.S7_MODE_HARD, reloaded.getS7ConsecutiveMode());
            assertFalse(reloaded.isS8AvoidConsecutiveLanguages());
            assertEquals(3, reloaded.getS8MaxLanguagesPerDaySoft());
            assertEquals(60, reloaded.getWeight("S9", 0));
        } finally {
            server.stop(0);
        }
    }

    private static void addTeacher(ManualTimetableModel model, String name, String code, Subject subj, List<SchoolClass> classes, int weekly) {
        var t = new ManualTimetableModel.ProfessorEntry(name, code, false);
        t.addAllocation(new ManualTimetableModel.AllocationEntry(subj, classes, weekly));
        model.addProfessor(t);
    }
}
