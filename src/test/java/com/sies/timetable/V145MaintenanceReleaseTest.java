package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.Loader;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.exporter.ExcelTimetableExporter;
import com.sies.timetable.exporter.PdfTimetableExporter;
import com.sies.timetable.exporter.StudentTimetableCsvExporter;
import com.sies.timetable.exporter.TeacherTimetableCsvExporter;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.reconciliation.ReconciliationReport;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.SolverDiagnosticsService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.AdaptiveRepairSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated verification suite for SIES Timetable Generator v1.4.5:
 *   - Part 2: H11 & H12 feasibility capacity matrix (5, 6, 7, 8p; full/partial/no recess; varied bells; practicals; multi-alloc; disable flags)
 *   - Part 3: H13 synchronized activities linked directly to Faculty Allocation (zero duplicate subjects/periods, reconciliation errors, exports, HTTP roundtrip)
 *   - Part 4: Distinct MOVE vs SWAP operations, AdaptiveRepairSolver DIRECT_CONFLICT_CLASSES + lean wide objective, honest TIMEOUT vs INFEASIBLE conflict counts,
 *             synchronizedActivityId protection, and realistic V/A Friday P2 <-> P6 (Teacher AJ / VII-D / Teacher NM) regression fixture.
 */
public class V145MaintenanceReleaseTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ManualTimetableModel createModel(
            Path tempDir,
            int startStd,
            int endStd,
            Map<Integer, Integer> divsByStd,
            List<Day> days,
            Map<Day, Integer> dailyPeriods,
            Map<Day, Boolean> recessOn,
            Map<Day, Integer> recessPos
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
            model.setDailyRecessEnabled(d, active && recessOn.getOrDefault(d, false));
            if (active && recessPos.containsKey(d)) {
                model.setDailyRecessOverride(d, recessPos.get(d));
            }
            if (active) total += p;
        }
        model.setWeeklyRequiredPeriodsPerClass(total);
        model.setStandardRange(startStd, endStd);
        for (Map.Entry<Integer, Integer> e : divsByStd.entrySet()) {
            model.setDivisionCount(e.getKey(), e.getValue());
        }
        model.setLinguisticSubjects(Collections.emptyList());
        for (String opt : List.of("H1", "H2", "H5", "H6", "H7", "H8", "H10")) {
            model.setHardConstraintEnabled(opt, false);
        }
        model.setHardConstraintEnabled("H11", true);
        model.setHardConstraintEnabled("H12", true);
        model.setHardConstraintEnabled("H13", true);
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9")) {
            model.setSoftConstraintEnabled(sid, false);
            model.setSoftConstraintWeight(sid, 0);
        }
        model.setS7ConsecutiveMode(SchoolConfig.S7_MODE_OFF);
        return model;
    }

    private static void addProf(ManualTimetableModel m, String code, String name, Subject subj, List<SchoolClass> classes, int weekly) {
        var t = new ManualTimetableModel.ProfessorEntry(name, code, false);
        t.addAllocation(new ManualTimetableModel.AllocationEntry(subj, classes, weekly));
        m.addProfessor(t);
    }

    private static Subject addSubj(ManualTimetableModel m, String code, String norm, SubjectCategory cat, boolean lab) {
        Subject s = new Subject(code, norm, cat, lab);
        m.addSubject(s);
        return s;
    }

    private static Map<Day, Integer> apjDailyPeriods() {
        return Map.of(
                Day.MONDAY, 9, Day.TUESDAY, 9, Day.WEDNESDAY, 9,
                Day.THURSDAY, 9, Day.FRIDAY, 9, Day.SATURDAY, 3
        );
    }

    private static Map<Day, Boolean> apjRecessEnabled() {
        return Map.of(
                Day.MONDAY, true, Day.TUESDAY, true, Day.WEDNESDAY, true,
                Day.THURSDAY, true, Day.FRIDAY, true, Day.SATURDAY, false
        );
    }

    private static Map<Day, Integer> apjRecessPos() {
        return Map.of(
                Day.MONDAY, 4, Day.TUESDAY, 4, Day.WEDNESDAY, 4,
                Day.THURSDAY, 4, Day.FRIDAY, 4
        );
    }

    private static SchoolConfig makeCfg(Path tempDir, List<Day> days, int ppd, int recessAfter) {
        ManualTimetableModel helper = new ManualTimetableModel();
        helper.setDays(days);
        helper.setSyncWeekdayLectures(false);
        helper.setSyncWeekdayRecess(false);
        helper.setSyncSaturdayLectures(false);
        helper.setSyncSaturdayRecess(false);
        for (Day d : Day.values()) {
            boolean active = days.contains(d);
            helper.setDailyPeriod(d, active ? ppd : 0);
            helper.setDailyRecessEnabled(d, active && recessAfter > 0 && recessAfter < ppd);
            if (active && recessAfter > 0) {
                helper.setDailyRecessOverride(d, recessAfter);
            }
        }
        helper.setWeeklyRequiredPeriodsPerClass(days.size() * ppd);
        SchoolConfig cfg = helper.buildSchoolConfig();
        cfg.setOutputDir(tempDir.toString());
        return cfg;
    }

    private static AllocationReconciler.ReconciliationResult buildRec(
            List<SchoolClass> classes,
            List<Teacher> teachers,
            List<Subject> subjects,
            List<TeachingAllocation> allocs
    ) {
        Map<String, SchoolClass> cm = new LinkedHashMap<>();
        classes.forEach(c -> cm.put(c.getCanonicalName(), c));
        Map<String, Teacher> tm = new LinkedHashMap<>();
        teachers.forEach(t -> tm.put(t.getCode(), t));
        Map<String, Subject> sm = new LinkedHashMap<>();
        subjects.forEach(s -> sm.put(s.getName(), s));
        return new AllocationReconciler.ReconciliationResult(
                classes, cm, teachers, tm, subjects, sm, allocs, Map.of(), new ReconciliationReport()
        );
    }

    // =========================================================================
    // PART 2: H11 & H12 FEASIBILITY & CAPACITY MATRIX
    // =========================================================================

    @Test
    void h11H12CapacityAllowsSevenAndEightWeeklyLecturesWithFullRecess(@TempDir Path tempDir) {
        List<Day> sixDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY, Day.SATURDAY);
        ManualTimetableModel model = createModel(tempDir, 5, 5, Map.of(5, 1), sixDays,
                apjDailyPeriods(), apjRecessEnabled(), apjRecessPos());
        SchoolClass c5a = model.getGeneratedClasses().get(0);

        Subject maths = addSubj(model, "MATHS", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject evs1 = addSubj(model, "EVS1", "EVS I", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = addSubj(model, "ENG", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject hist = addSubj(model, "HIST", "HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = addSubj(model, "SCI", "SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject mar = addSubj(model, "MAR", "MARATHI", SubjectCategory.CORE_ACADEMIC, false);
        Subject hin = addSubj(model, "HIN", "HINDI", SubjectCategory.CORE_ACADEMIC, false);
        Subject geo = addSubj(model, "GEO", "GEOGRAPHY", SubjectCategory.CORE_ACADEMIC, false);

        // Total = 8 + 7 + 6 + 5 + 5 + 5 + 6 + 6 = 48
        addProf(model, "T1", "One", maths, List.of(c5a), 8);
        addProf(model, "T2", "Two", evs1, List.of(c5a), 7);
        addProf(model, "T3", "Three", eng, List.of(c5a), 6);
        addProf(model, "T4", "Four", hist, List.of(c5a), 5);
        addProf(model, "T5", "Five", sci, List.of(c5a), 5);
        addProf(model, "T6", "Six", mar, List.of(c5a), 5);
        addProf(model, "T7", "Seven", hin, List.of(c5a), 6);
        addProf(model, "T8", "Eight", geo, List.of(c5a), 6);

        SchoolConfig cfg = model.buildSchoolConfig();
        InputValidator.DailyCapacityBreakdown cap8 = InputValidator.computeSubjectDistributionCapacity(cfg, 8);
        assertEquals(5, cap8.recessDays());
        assertEquals(1, cap8.nonRecessDays());
        assertEquals(11, cap8.maxH11());
        assertEquals(12, cap8.maxH12());
        assertEquals(11, cap8.effectiveMax());

        InputValidator.DailyCapacityBreakdown cap5 = InputValidator.computeSubjectDistributionCapacity(cfg, 5);
        assertEquals(6, cap5.maxH12());
        assertEquals(6, cap5.effectiveMax());

        TimetableService.GenerationResult res = TimetableService.generate(model, null);
        assertTrue(res.isSuccess(), "Expected 7- and 8-period theory subjects to solve cleanly with H11+H12 enabled: " + res.errorMessage());
        assertEquals(0, res.validationResult().totalHardViolations());
    }

    @Test
    void h11H12CapacityReproducesExactMaxSixWithoutRecessAndPartialRecess(@TempDir Path tempDir) {
        List<Day> sixDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY, Day.SATURDAY);
        Map<Day, Boolean> noRecess = new EnumMap<>(Day.class);
        for (Day d : sixDays) noRecess.put(d, false);

        ManualTimetableModel noRecessModel = createModel(tempDir, 5, 5, Map.of(5, 1), sixDays,
                apjDailyPeriods(), noRecess, Map.of());
        SchoolClass c5a = noRecessModel.getGeneratedClasses().get(0);
        Subject maths = addSubj(noRecessModel, "MATHS", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject evs1 = addSubj(noRecessModel, "EVS1", "EVS I", SubjectCategory.CORE_ACADEMIC, false);
        Subject fill = addSubj(noRecessModel, "FILL", "FILLER", SubjectCategory.CORE_ACADEMIC, false);
        addProf(noRecessModel, "T1", "One", maths, List.of(c5a), 8);
        addProf(noRecessModel, "T2", "Two", evs1, List.of(c5a), 7);
        addProf(noRecessModel, "T3", "Three", fill, List.of(c5a), 33);

        SchoolConfig noRecessCfg = noRecessModel.buildSchoolConfig();
        InputValidator.DailyCapacityBreakdown capNoRecess = InputValidator.computeSubjectDistributionCapacity(noRecessCfg, 8);
        assertEquals(0, capNoRecess.recessDays());
        assertEquals(6, capNoRecess.nonRecessDays());
        assertEquals(6, capNoRecess.maxH11());
        assertEquals(12, capNoRecess.maxH12());

        AllocationReconciler.ReconciliationResult rec = noRecessModel.toReconciliationResult(noRecessCfg);
        List<InputValidator.ValidationCheckResult> checks = InputValidator.validate(rec, noRecessCfg);
        assertTrue(checks.stream().anyMatch(c -> !"PASS".equals(c.status())
                && "H11_Recess_Separation_Capacity".equals(c.category())
                && c.issueExplanation().contains("0 recess day(s)")
                && c.issueExplanation().contains("6 non-recess day(s)")
                && c.targetEntity().contains("MATHS")));

        SolverDiagnosticsService.SolverDiagnosticsReport diag =
                SolverDiagnosticsService.buildFailureDiagnostics("Infeasible", "INFEASIBLE", null, rec, noRecessCfg, checks, 0.1);
        assertTrue(diag.diagnostics().stream().anyMatch(d -> "H11".equals(d.constraintId())));

        // Partial recess: Mon-Wed with recess, Thu-Fri without recess => 3*2 + 2*1 = 8
        List<Day> fiveDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        Map<Day, Integer> fiveP = Map.of(Day.MONDAY, 8, Day.TUESDAY, 8, Day.WEDNESDAY, 8, Day.THURSDAY, 8, Day.FRIDAY, 8);
        Map<Day, Boolean> partialRecess = Map.of(Day.MONDAY, true, Day.TUESDAY, true, Day.WEDNESDAY, true, Day.THURSDAY, false, Day.FRIDAY, false);
        Map<Day, Integer> partialPos = Map.of(Day.MONDAY, 4, Day.TUESDAY, 4, Day.WEDNESDAY, 4);
        ManualTimetableModel partialModel = createModel(tempDir, 5, 5, Map.of(5, 1), fiveDays, fiveP, partialRecess, partialPos);
        InputValidator.DailyCapacityBreakdown capPartial = InputValidator.computeSubjectDistributionCapacity(partialModel.buildSchoolConfig(), 8);
        assertEquals(3, capPartial.recessDays());
        assertEquals(2, capPartial.nonRecessDays());
        assertEquals(8, capPartial.maxH11());
        assertEquals(10, capPartial.maxH12());
        assertEquals(8, capPartial.effectiveMax());

        // Varied daily bell schedule: Mon-Thu 9p recess after P4, Fri 7p recess after P3, Sat 4p no recess => 5*2 + 1 = 11
        Map<Day, Integer> variedP = Map.of(Day.MONDAY, 9, Day.TUESDAY, 9, Day.WEDNESDAY, 9, Day.THURSDAY, 9, Day.FRIDAY, 7, Day.SATURDAY, 4);
        Map<Day, Integer> variedPos = Map.of(Day.MONDAY, 4, Day.TUESDAY, 4, Day.WEDNESDAY, 4, Day.THURSDAY, 4, Day.FRIDAY, 3);
        ManualTimetableModel variedModel = createModel(tempDir, 5, 5, Map.of(5, 1), sixDays, variedP, apjRecessEnabled(), variedPos);
        InputValidator.DailyCapacityBreakdown capVaried = InputValidator.computeSubjectDistributionCapacity(variedModel.buildSchoolConfig(), 8);
        assertEquals(11, capVaried.maxH11());
    }

    @Test
    void h11H12MultiAllocationAggregationPracticalExemptionsAndDisableFlags(@TempDir Path tempDir) {
        List<Day> fiveDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        Map<Day, Integer> fiveP = Map.of(Day.MONDAY, 6, Day.TUESDAY, 6, Day.WEDNESDAY, 6, Day.THURSDAY, 6, Day.FRIDAY, 6);
        Map<Day, Boolean> noRecess = Map.of(Day.MONDAY, false, Day.TUESDAY, false, Day.WEDNESDAY, false, Day.THURSDAY, false, Day.FRIDAY, false);

        ManualTimetableModel model = createModel(tempDir, 5, 5, Map.of(5, 1), fiveDays, fiveP, noRecess, Map.of());
        SchoolClass c5a = model.getGeneratedClasses().get(0);
        Subject math = addSubj(model, "MATH", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sciLab = addSubj(model, "SCI_LAB", "SCIENCE LAB", SubjectCategory.ACTIVITY, true);
        Subject eng = addSubj(model, "ENG", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject oth = addSubj(model, "OTH", "OTHER", SubjectCategory.CORE_ACADEMIC, false);

        // Two separate allocations of MATH summing to 7 (4 + 3), plus an 8-period practical lab (exempt from H11/H12)
        addProf(model, "T1", "One", math, List.of(c5a), 4);
        addProf(model, "T2", "Two", math, List.of(c5a), 3);
        addProf(model, "T3", "Three", sciLab, List.of(c5a), 8);
        addProf(model, "T4", "Four", eng, List.of(c5a), 5);
        addProf(model, "T5", "Five", oth, List.of(c5a), 10);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        List<InputValidator.ValidationCheckResult> checks = InputValidator.validate(rec, cfg);
        assertTrue(checks.stream().anyMatch(c -> !"PASS".equals(c.status())
                && "H11_Recess_Separation_Capacity".equals(c.category()) && c.issueExplanation().contains("MATHS")));
        assertFalse(checks.stream().anyMatch(c -> !"PASS".equals(c.status()) && c.issueExplanation().contains("SCIENCE LAB")));

        // Disabling H11 lets MATH (7/wk, max 2/day under H12) solve cleanly; H12 still caps ENG (5/wk) at 1/day!
        model.setHardConstraintEnabled("H11", false);
        model.setHardConstraintEnabled("H12", true);
        TimetableService.GenerationResult resH11Off = TimetableService.generate(model, null);
        assertTrue(resH11Off.isSuccess(), "Expected solve with H11=false and H12=true to succeed: " + resH11Off.errorMessage());
        assertEquals(0, resH11Off.validationResult().totalHardViolations());
        SchoolClass cls5A = resH11Off.reconciliationResult().classes().get(0);
        for (Day d : fiveDays) {
            long engCount = resH11Off.schedule().getAssignmentsForClassAndDay(cls5A, d).stream()
                    .filter(a -> "ENGLISH".equalsIgnoreCase(a.subject().getNormalizedName())).count();
            long mathCount = resH11Off.schedule().getAssignmentsForClassAndDay(cls5A, d).stream()
                    .filter(a -> "MATHS".equalsIgnoreCase(a.subject().getNormalizedName())).count();
            assertTrue(engCount <= 1, "H12 must cap 5/wk ENGLISH at 1/day even when H11 is disabled.");
            assertTrue(mathCount <= 2, "H12 must cap aggregated 7/wk MATHS (4+3) at 2/day.");
        }

        // With H11=true and H12=false and recess enabled, H11 still enforces recess separation
        Map<Day, Boolean> allRecess = Map.of(Day.MONDAY, true, Day.TUESDAY, true, Day.WEDNESDAY, true, Day.THURSDAY, true, Day.FRIDAY, true);
        Map<Day, Integer> recess3 = Map.of(Day.MONDAY, 3, Day.TUESDAY, 3, Day.WEDNESDAY, 3, Day.THURSDAY, 3, Day.FRIDAY, 3);
        ManualTimetableModel h12OffModel = createModel(tempDir, 5, 5, Map.of(5, 1), fiveDays, fiveP, allRecess, recess3);
        h12OffModel.setHardConstraintEnabled("H11", true);
        h12OffModel.setHardConstraintEnabled("H12", false);
        SchoolClass h5a = h12OffModel.getGeneratedClasses().get(0);
        Subject m2 = addSubj(h12OffModel, "MATH", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject e2 = addSubj(h12OffModel, "ENG", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject o2a = addSubj(h12OffModel, "OTH1", "OTHER1", SubjectCategory.CORE_ACADEMIC, false);
        Subject o2b = addSubj(h12OffModel, "OTH2", "OTHER2", SubjectCategory.CORE_ACADEMIC, false);
        addProf(h12OffModel, "T1", "One", m2, List.of(h5a), 7);
        addProf(h12OffModel, "T2", "Two", e2, List.of(h5a), 5);
        addProf(h12OffModel, "T3", "Three", o2a, List.of(h5a), 9);
        addProf(h12OffModel, "T4", "Four", o2b, List.of(h5a), 9);
        TimetableService.GenerationResult resH12Off = TimetableService.generate(h12OffModel, null);
        assertTrue(resH12Off.isSuccess(), "Expected solve with H11=true and H12=false to succeed: " + resH12Off.errorMessage());
        assertEquals(0, resH12Off.validationResult().totalHardViolations());
        assertEquals("PASS", resH12Off.validationResult().checks().stream()
                .filter(c -> "H11".equals(c.constraintId())).findFirst().orElseThrow().status());
        assertEquals("DISABLED", resH12Off.validationResult().checks().stream()
                .filter(c -> "H12".equals(c.constraintId())).findFirst().orElseThrow().status());
    }

    // =========================================================================
    // PART 3: H13 SYNCHRONIZED ACTIVITIES LINKED TO FACULTY ALLOCATION
    // =========================================================================

    @Test
    void linkedSyncActivityReusesFacultyAllocationWithoutDoubleCountingAndExportsCleanly(@TempDir Path tempDir) throws Exception {
        List<Day> fiveDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        Map<Day, Integer> fiveP = Map.of(Day.MONDAY, 6, Day.TUESDAY, 6, Day.WEDNESDAY, 6, Day.THURSDAY, 6, Day.FRIDAY, 6);
        Map<Day, Boolean> allRecess = Map.of(Day.MONDAY, true, Day.TUESDAY, true, Day.WEDNESDAY, true, Day.THURSDAY, true, Day.FRIDAY, true);
        Map<Day, Integer> recess3 = Map.of(Day.MONDAY, 3, Day.TUESDAY, 3, Day.WEDNESDAY, 3, Day.THURSDAY, 3, Day.FRIDAY, 3);

        ManualTimetableModel model = createModel(tempDir, 7, 7, Map.of(7, 4), fiveDays, fiveP, allRecess, recess3);
        List<SchoolClass> divs = model.getGeneratedClasses(); // 7-A, 7-B, 7-C, 7-D
        SchoolClass c7A = divs.get(0), c7B = divs.get(1), c7C = divs.get(2), c7D = divs.get(3);

        Subject scout = addSubj(model, "SCOUT & GUIDE", "SCOUT & GUIDE", SubjectCategory.ACTIVITY, false);
        Subject maths = addSubj(model, "MATHS", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = addSubj(model, "ENG", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = addSubj(model, "SCI", "SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject soc = addSubj(model, "SOC", "SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);

        // Actual Faculty Allocations: SCOUT & GUIDE already exists with 1/wk per division (total 30/wk per division — NOT 31!)
        addProf(model, "JN", "J. Nair", scout, List.of(c7A), 1);
        addProf(model, "NU", "N. Upadhyay", scout, List.of(c7B), 1);
        addProf(model, "SS", "S. Sharma", scout, List.of(c7C), 1);
        addProf(model, "DS", "D. Singh", scout, List.of(c7D), 1);

        // 8 + 7 + 7 + 7 = 29 regular + 1 linked SCOUT & GUIDE = 30 exact!
        addProf(model, "M1", "Math One", maths, List.of(c7A, c7B), 8);
        addProf(model, "M2", "Math Two", maths, List.of(c7C, c7D), 8);
        addProf(model, "E1", "Eng One", eng, List.of(c7A, c7B), 7);
        addProf(model, "E2", "Eng Two", eng, List.of(c7C, c7D), 7);
        addProf(model, "S1", "Sci One", sci, List.of(c7A, c7B), 7);
        addProf(model, "S2", "Sci Two", sci, List.of(c7C, c7D), 7);
        addProf(model, "O1", "Soc One", soc, List.of(c7A, c7B), 7);
        addProf(model, "O2", "Soc Two", soc, List.of(c7C, c7D), 7);

        SynchronizedActivity linkedScout = new SynchronizedActivity(
                "scout_std7", "SCOUT & GUIDE", 7, true, List.of(),
                1, 1, List.of(), List.of(),
                null, Map.of(c7A.getCanonicalName(), "JN", c7B.getCanonicalName(), "NU", c7C.getCanonicalName(), "SS", c7D.getCanonicalName(), "DS"),
                "School Ground", true, "SCOUT & GUIDE"
        );
        model.setSynchronizedActivities(List.of(linkedScout));

        SchoolConfig cfg = model.buildSchoolConfig();
        for (SchoolClass sc : divs) {
            assertEquals(0, cfg.getTotalSynchronizedPeriodsForClass(sc), "Linked activity must not add extra periods.");
        }
        ManualTimetableModel.ValidationReport report = model.validate();
        assertTrue(report.isValid(), "Linked SCOUT & GUIDE should reconcile with zero errors: " + report.errors());

        TimetableService.GenerationResult res = TimetableService.generate(model, null);
        assertTrue(res.isSuccess(), "Expected linked SCOUT & GUIDE solve to succeed: " + res.errorMessage());
        assertEquals(0, res.validationResult().totalHardViolations());
        assertEquals("PASS", res.validationResult().checks().stream()
                .filter(c -> "H9".equals(c.constraintId())).findFirst().orElseThrow().status());
        assertEquals("PASS", res.validationResult().checks().stream()
                .filter(c -> "H13".equals(c.constraintId())).findFirst().orElseThrow().status());

        Map<String, String> expectedTeacherByDiv = Map.of(
                c7A.getCanonicalName(), "JN", c7B.getCanonicalName(), "NU",
                c7C.getCanonicalName(), "SS", c7D.getCanonicalName(), "DS"
        );
        Set<String> slotSignatures = new HashSet<>();
        for (SchoolClass sc : res.reconciliationResult().classes()) {
            List<ScheduleAssignment> scoutRows = res.schedule().getAssignmentsForClass(sc).stream()
                    .filter(a -> "scout_std7".equals(a.synchronizedActivityId()))
                    .toList();
            assertEquals(1, scoutRows.size(), "Each division must get exactly 1 SCOUT & GUIDE session (no double counting).");
            ScheduleAssignment sa = scoutRows.get(0);
            assertNotNull(sa.allocation(), "Linked H13 assignment must preserve original TeachingAllocation identity.");
            assertEquals("SCOUT & GUIDE", sa.subject().getNormalizedName());
            assertEquals(expectedTeacherByDiv.get(sc.getCanonicalName()), sa.teacher().getCode(),
                    "Linked H13 assignment must retain original faculty code.");
            slotSignatures.add(sa.getDay().name() + "_P" + sa.getPeriodIndex());
        }
        assertEquals(1, slotSignatures.size(), "All four Standard 7 divisions must attend SCOUT & GUIDE simultaneously.");

        // Verify exports retain original subject identity & teacher codes
        Path studentCsv = tempDir.resolve("student_timetable.csv");
        Path teacherCsv = tempDir.resolve("teacher_timetable.csv");
        Path xlsxFile = tempDir.resolve("master.xlsx");
        Path pdfDir = tempDir.resolve("pdfs");
        StudentTimetableCsvExporter.export(res.schedule(), res.reconciliationResult(), res.config(), studentCsv.toString());
        TeacherTimetableCsvExporter.export(res.schedule(), res.reconciliationResult(), res.config(), teacherCsv.toString());
        ExcelTimetableExporter.export(res.schedule(), res.reconciliationResult(), res.validationResult(), res.config(), xlsxFile.toString());
        PdfTimetableExporter.exportAllClasses(res.schedule(), res.reconciliationResult(), res.config(), pdfDir.toFile());

        String sCsv = Files.readString(studentCsv, StandardCharsets.UTF_8);
        String tCsv = Files.readString(teacherCsv, StandardCharsets.UTF_8);
        assertTrue(sCsv.contains("SCOUT & GUIDE"));
        assertTrue(sCsv.contains("JN") && sCsv.contains("NU") && sCsv.contains("SS") && sCsv.contains("DS"));
        assertTrue(tCsv.contains("SCOUT & GUIDE"));
        try (Workbook wb = new XSSFWorkbook(new FileInputStream(xlsxFile.toFile()))) {
            boolean found = false;
            for (Sheet sh : wb) {
                for (Row r : sh) {
                    for (var cell : r) {
                        if (cell.toString().contains("SCOUT & GUIDE")) found = true;
                    }
                }
            }
            assertTrue(found, "Excel workbook must preserve SCOUT & GUIDE identity.");
        }
        assertTrue(Files.exists(pdfDir));
        assertTrue(Files.list(pdfDir).anyMatch(p -> p.toString().endsWith(".pdf")));

        // Verify mismatched sessions*duration vs Faculty Allocation is explicitly rejected (never invented)
        SynchronizedActivity mismatchedFreq = new SynchronizedActivity(
                "scout_std7", "SCOUT & GUIDE", 7, true, List.of(),
                2, 1, List.of(), List.of(), null, Map.of(), null, true, "SCOUT & GUIDE"
        );
        model.setSynchronizedActivities(List.of(mismatchedFreq));
        ManualTimetableModel.ValidationReport mismatchRep = model.validate();
        assertFalse(mismatchRep.isValid(), "Incompatible sessions*duration vs Faculty Allocation must fail validation.");
        assertTrue(mismatchRep.errors().stream().anyMatch(e -> e.contains("SCOUT & GUIDE")));

        // Verify missing division allocation for a linked subject is rejected
        model.setSynchronizedActivities(List.of(new SynchronizedActivity(
                "maths_mismatch", "MATHS", 7, false, List.of(c7A.getCanonicalName(), c7B.getCanonicalName()),
                1, 1, List.of(), List.of(), null, Map.of(), null, true, "MATHS"
        )));
        assertFalse(model.validate().isValid());
    }

    @Test
    void httpRoundtripPreservesLinkedSubjectCodeAndEnforcesMoveVsSwap(@TempDir Path tempDir) throws Exception {
        ManualTimetableModel model = createModel(tempDir, 5, 5, Map.of(5, 2),
                List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY),
                Map.of(Day.MONDAY, 5, Day.TUESDAY, 5, Day.WEDNESDAY, 5, Day.THURSDAY, 5, Day.FRIDAY, 5),
                Map.of(Day.MONDAY, true, Day.TUESDAY, true, Day.WEDNESDAY, true, Day.THURSDAY, true, Day.FRIDAY, true),
                Map.of(Day.MONDAY, 2, Day.TUESDAY, 2, Day.WEDNESDAY, 2, Day.THURSDAY, 2, Day.FRIDAY, 2));
        List<SchoolClass> divs = model.getGeneratedClasses();
        SchoolClass c5A = divs.get(0), c5B = divs.get(1);
        Subject scout = addSubj(model, "SCOUT", "SCOUT & GUIDE", SubjectCategory.ACTIVITY, false);
        Subject math = addSubj(model, "MATH", "MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = addSubj(model, "ENG", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = addSubj(model, "SCI", "SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject hist = addSubj(model, "HIST", "HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        addProf(model, "T1", "One", scout, List.of(c5A, c5B), 1);
        addProf(model, "T2", "Two", math, List.of(c5A), 6);
        addProf(model, "T3", "Three", math, List.of(c5B), 6);
        addProf(model, "T4", "Four", eng, List.of(c5A), 6);
        addProf(model, "T5", "Five", eng, List.of(c5B), 6);
        addProf(model, "T6", "Six", sci, List.of(c5A), 6);
        addProf(model, "T7", "Seven", sci, List.of(c5B), 6);
        addProf(model, "T8", "Eight", hist, List.of(c5A), 6);
        addProf(model, "T9", "Nine", hist, List.of(c5B), 6);
        model.setSynchronizedActivities(List.of(new SynchronizedActivity(
                "scout_std5", "SCOUT & GUIDE", 5, true, List.of(),
                1, 1, List.of(), List.of(), "T1", Map.of(), null, true, "SCOUT"
        )));

        TimetableService.GenerationResult gen = TimetableService.generate(model, null);
        assertTrue(gen.isSuccess(), "Expected 25/25 linked schedule solve to succeed: " + gen.errorMessage());

        // Also build a clean sparse snapshot with a genuine empty period so HTTP MOVE-to-FREE vs MOVE-to-occupied are both exercised
        SchoolConfig sparseCfg = gen.config();
        SchoolClass s5A = gen.reconciliationResult().classes().get(0);
        List<ScheduleAssignment> trimmedList = new ArrayList<>();
        Day emptyDay = null;
        int emptyP = -1;
        for (ScheduleAssignment sa : gen.schedule().getAssignments()) {
            if (emptyDay == null && sa.schoolClass().equals(s5A) && !sa.isSynchronizedActivity()) {
                emptyDay = sa.getDay();
                emptyP = sa.getPeriodIndex();
                continue; // leave this slot genuinely vacant
            }
            trimmedList.add(sa);
        }
        assertNotNull(emptyDay);
        Schedule sparseSched = new Schedule(trimmedList);
        TimetableService.GenerationResult sparseGen = new TimetableService.GenerationResult(
                true, null, sparseSched, gen.reconciliationResult(),
                ScheduleValidator.validate(sparseSched, gen.reconciliationResult(), sparseCfg, List.of()),
                sparseCfg, tempDir.toFile(), null, null, null, null, 0.1,
                null, null, List.of(), null
        );

        File cfgYaml = tempDir.resolve("school-config.yaml").toFile();
        Files.writeString(cfgYaml.toPath(), "schedule:\n  periods_per_day: 5\n", StandardCharsets.UTF_8);

        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(cfgYaml);
        server.getActiveModel().setDays(model.getDays());
        server.getActiveModel().setStandardRange(5, 5);
        server.getActiveModel().setDivisionCount(5, 2);
        server.getActiveModel().setSynchronizedActivities(model.getSynchronizedActivities());
        server.getEditorService().commitGeneratedResult(sparseGen);
        server.start();

        try {
            int port = server.getPort();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

            HttpResponse<String> hResp = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, hResp.statusCode());
            assertEquals("1.4.5", MAPPER.readTree(hResp.body()).get("apiVersion").asText());

            HttpResponse<String> mResp = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/setup/model")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mResp.statusCode());
            JsonNode acts = MAPPER.readTree(mResp.body()).get("model").get("synchronizedActivities");
            assertEquals("SCOUT", acts.get(0).get("linkedSubjectCode").asText());

            ScheduleAssignment occ1 = null, occ2 = null;
            for (ScheduleAssignment sa : sparseSched.getAssignmentsForClass(s5A)) {
                if (!sa.isSynchronizedActivity()) {
                    if (occ1 == null) occ1 = sa;
                    else if (occ2 == null && !sa.subject().equals(occ1.subject())) occ2 = sa;
                }
            }
            assertNotNull(occ1);
            assertNotNull(occ2);
            assertNotNull(emptyDay);

            // MOVE into occupied slot MUST return 400 Bad Request (never silently swapped!)
            String moveOccupiedJson = String.format(
                    "{\"classId\":\"%s\",\"source\":{\"day\":\"%s\",\"period\":%d},\"target\":{\"day\":\"%s\",\"period\":%d},\"operation\":\"MOVE\"}",
                    s5A.getCanonicalName(), occ1.getDay().name(), occ1.getPeriodIndex(), occ2.getDay().name(), occ2.getPeriodIndex());
            HttpResponse<String> badMove = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/schedule/edit/validate"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(moveOccupiedJson)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badMove.statusCode());
            assertTrue(badMove.body().toLowerCase().contains("occupied"));

            // Valid MOVE into empty slot leaves source vacant & sets operation=MOVE
            String moveFreeJson = String.format(
                    "{\"classId\":\"%s\",\"source\":{\"day\":\"%s\",\"period\":%d},\"target\":{\"day\":\"%s\",\"period\":%d},\"operation\":\"MOVE\"}",
                    s5A.getCanonicalName(), occ1.getDay().name(), occ1.getPeriodIndex(), emptyDay.name(), emptyP);
            HttpResponse<String> okMove = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/schedule/edit/validate"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(moveFreeJson)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okMove.statusCode());
            JsonNode moveNode = MAPPER.readTree(okMove.body());
            assertEquals("MOVE", moveNode.get("preview").get("operation").asText());
        } finally {
            server.stop(0);
        }
    }

    // =========================================================================
    // PART 4: MOVE vs SWAP, ADAPTIVE REPAIR, CONFLICT COUNTS, V/A FRI P2 <-> P6
    // =========================================================================

    @Test
    void moveAndSwapAreDistinctAndFailedOrInfeasibleRepairReportsZeroRemainingOnCleanSchedule(@TempDir Path tempDir) {
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        SchoolConfig cfg = makeCfg(tempDir, days, 3, 1);
        for (String h : List.of("H1", "H2", "H5", "H6", "H7", "H8", "H10", "H11", "H12")) {
            cfg.setHardConstraintEnabled(h, false);
        }

        SchoolClass cA = new SchoolClass(5, "A");
        SchoolClass cB = new SchoolClass(5, "B");
        Teacher tM = new Teacher("TM", "Math T", 2, 0, false);
        Teacher tE = new Teacher("TE", "Eng T", 1, 0, false);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);

        TeachingAllocation aAM = new TeachingAllocation(1, cA, tM, math, 1, 0);
        TeachingAllocation aAE = new TeachingAllocation(2, cA, tE, eng, 1, 0);
        TeachingAllocation aBM = new TeachingAllocation(3, cB, tM, math, 1, 0);
        AllocationReconciler.ReconciliationResult rec = buildRec(List.of(cA, cB), List.of(tM, tE), List.of(math, eng), List.of(aAM, aAE, aBM));

        Period p1 = cfg.getPeriods().get(1);
        Period p2 = cfg.getPeriods().get(2);
        List<ScheduleAssignment> assigns = List.of(
                new ScheduleAssignment(cA, new TimeSlot(Day.MONDAY, p1), tM, math, aAM),
                new ScheduleAssignment(cA, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(3)), tE, eng, aAE),
                new ScheduleAssignment(cB, new TimeSlot(Day.MONDAY, p2), tM, math, aBM)
        );
        Schedule baseline = new Schedule(assigns);
        ScheduleValidator.ScheduleValidationResult baseVal = ScheduleValidator.validate(baseline, rec, cfg, List.of());
        assertTrue(baseVal.allHardConstraintsPassed());

        ScheduleEditorService editor = new ScheduleEditorService();
        editor.commitGeneratedResult(new TimetableService.GenerationResult(
                true, null, baseline, rec, baseVal, cfg, tempDir.toFile(), null, null, null, null, 0.1,
                null, null, List.of(), null
        ));

        // 1. Valid MOVE into empty slot (5-A Mon P1 -> Tue P1) leaves Mon P1 vacant
        ScheduleEditorService.EditValidationOutcome moveValid = editor.validateEdit("5-A", "MONDAY", 1, "TUESDAY", 1, "MOVE");
        assertTrue(moveValid.isValid());
        assertEquals("MOVE", moveValid.preview().operation());
        assertTrue(moveValid.preview().affectedEntries().get(0).after().isFree());

        // 2. MOVE into occupied slot rejected
        assertThrows(IllegalArgumentException.class, () -> editor.validateEdit("5-A", "MONDAY", 1, "MONDAY", 3, "MOVE"));

        // 3. MOVE from empty slot rejected
        assertThrows(IllegalArgumentException.class, () -> editor.validateEdit("5-A", "MONDAY", 2, "TUESDAY", 1, "MOVE"));

        // 4. Direct MOVE causing H4 teacher clash (5-A Mon P1 -> Mon P2 where TM teaches 5-B!)
        ScheduleEditorService.EditValidationOutcome clashMove = editor.validateEdit("5-A", "MONDAY", 1, "MONDAY", 2, "MOVE");
        assertFalse(clashMove.isValid());
        assertTrue(clashMove.errors().stream().anyMatch(e -> e.contains("H4")));

        // 5. Adaptive repair resolves clashMove by moving 5-B's TM slot elsewhere!
        AdaptiveRepairSolver.RepairResult repaired = AdaptiveRepairSolver.repair(
                baseline, rec, cfg, Map.of(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.MOVE, "5-A",
                        Day.MONDAY, 1, Day.MONDAY, 2, null, 8
                )
        );
        assertTrue(repaired.canApply(), "Expected adaptive MOVE repair to move 5-B's conflicting slot: " + repaired.message());
        assertTrue(repaired.independentValidationPassed());
        assertEquals(0, repaired.conflicts().remainingCount());

        // 6. Lock 5-B Mon P2 with HARD_LOCK => repair MUST report INFEASIBLE, keep remainingCount == 0 (untouched clean schedule!)
        Map<SlotKey, ProtectionLevel> hardLocks = Map.of(SlotKey.of(cB, Day.MONDAY, 2), ProtectionLevel.HARD_LOCK);
        AdaptiveRepairSolver.RepairResult blocked = AdaptiveRepairSolver.repair(
                baseline, rec, cfg, hardLocks,
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.MOVE, "5-A",
                        Day.MONDAY, 1, Day.MONDAY, 2, null, 5
                )
        );
        assertFalse(blocked.canApply());
        assertEquals(AdaptiveRepairSolver.RepairStatus.INFEASIBLE, blocked.status());
        assertEquals(0, blocked.conflicts().preExistingCount());
        assertEquals(1, blocked.conflicts().introducedByEditCount());
        assertEquals(0, blocked.conflicts().resolvedCount());
        assertEquals(0, blocked.conflicts().remainingCount(), "Untouched clean schedule MUST report 0 active remaining conflicts!");
    }

    @Test
    void realisticVAFriP2P6SwapTriggersDirectConflictClassesAndAccurateConflictCounts(@TempDir Path tempDir) {
        Loader.loadNativeLibraries();
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        SchoolConfig cfg = makeCfg(tempDir, days, 9, 4);
        cfg.setH2MaxContinuousLectures(2);
        cfg.setHardConstraintEnabled("H1", false);
        cfg.setHardConstraintEnabled("H2", true);
        cfg.setHardConstraintEnabled("H5", false);
        cfg.setHardConstraintEnabled("H6", false);
        cfg.setHardConstraintEnabled("H7", false);
        cfg.setHardConstraintEnabled("H8", false);
        cfg.setHardConstraintEnabled("H10", false);
        cfg.setHardConstraintEnabled("H11", true);
        cfg.setHardConstraintEnabled("H12", true);

        SchoolClass vA = new SchoolClass(5, "A");
        SchoolClass viiD = new SchoolClass(7, "D");
        SchoolClass viiB = new SchoolClass(7, "B");

        Teacher tAJ = new Teacher("AJ", "A. Joshi", 2, 0, false);
        Teacher tNM = new Teacher("NM", "N. Mehta", 7, 0, false);
        Subject evs2 = new Subject("EVS II", SubjectCategory.CORE_ACADEMIC, false);
        Subject maths = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject comp = new Subject("COMPUTER", SubjectCategory.CORE_ACADEMIC, false);

        // Give V/A MATHS 6 weekly lectures (Mon-Thu P1 + Fri P4, P6) so H12 legitimately allows 2/day
        TeachingAllocation vaEvs2 = new TeachingAllocation(1, vA, tAJ, evs2, 1, 0);
        TeachingAllocation vaMaths = new TeachingAllocation(2, vA, tNM, maths, 6, 0);
        TeachingAllocation viiDSci = new TeachingAllocation(3, viiD, tAJ, sci, 1, 0);
        TeachingAllocation viiBComp = new TeachingAllocation(4, viiB, tNM, comp, 1, 0);
        AllocationReconciler.ReconciliationResult rec = buildRec(
                List.of(vA, viiD, viiB),
                List.of(tAJ, tNM),
                List.of(evs2, maths, sci, comp),
                List.of(vaEvs2, vaMaths, viiDSci, viiBComp)
        );

        Map<Integer, Period> pMap = cfg.getPeriods();
        Schedule baseline = new Schedule(List.of(
                new ScheduleAssignment(vA, new TimeSlot(Day.MONDAY, pMap.get(1)), tNM, maths, vaMaths),
                new ScheduleAssignment(vA, new TimeSlot(Day.TUESDAY, pMap.get(1)), tNM, maths, vaMaths),
                new ScheduleAssignment(vA, new TimeSlot(Day.WEDNESDAY, pMap.get(1)), tNM, maths, vaMaths),
                new ScheduleAssignment(vA, new TimeSlot(Day.THURSDAY, pMap.get(1)), tNM, maths, vaMaths),
                new ScheduleAssignment(vA, new TimeSlot(Day.FRIDAY, pMap.get(2)), tAJ, evs2, vaEvs2),
                new ScheduleAssignment(vA, new TimeSlot(Day.FRIDAY, pMap.get(4)), tNM, maths, vaMaths),
                new ScheduleAssignment(vA, new TimeSlot(Day.FRIDAY, pMap.get(6)), tNM, maths, vaMaths),
                new ScheduleAssignment(viiD, new TimeSlot(Day.FRIDAY, pMap.get(6)), tAJ, sci, viiDSci),
                new ScheduleAssignment(viiB, new TimeSlot(Day.FRIDAY, pMap.get(3)), tNM, comp, viiBComp)
        ));
        ScheduleValidator.ScheduleValidationResult baseVal = ScheduleValidator.validate(baseline, rec, cfg, List.of());
        assertTrue(baseVal.allHardConstraintsPassed(), "Fixture baseline must start clean: " + baseVal.getHardViolations());

        ScheduleEditorService editor = new ScheduleEditorService();
        editor.commitGeneratedResult(new TimetableService.GenerationResult(
                true, null, baseline, rec, baseVal, cfg, tempDir.toFile(), null, null, null, null, 0.1,
                null, null, List.of(), null
        ));
        ScheduleEditorService.EditValidationOutcome direct = editor.validateEdit("5-A", "FRIDAY", 2, "FRIDAY", 6, "SWAP");
        assertFalse(direct.isValid());
        assertEquals("SWAP", direct.preview().operation());
        assertTrue(direct.errors().stream().anyMatch(e -> e.contains("H4") && e.contains("AJ")));
        assertTrue(direct.errors().stream().anyMatch(e -> e.contains("H2") && e.contains("NM")));
        assertTrue(direct.errors().stream().anyMatch(e -> e.contains("H11") && e.contains("MATHS")));

        AdaptiveRepairSolver.RepairResult repair = AdaptiveRepairSolver.repair(
                baseline, rec, cfg, Map.of(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP, "5-A",
                        Day.FRIDAY, 2, Day.FRIDAY, 6, null, 10
                )
        );
        assertTrue(repair.canApply(), "Expected V/A Friday P2 <-> P6 regression repair to succeed: " + repair.message());
        assertTrue(repair.independentValidationPassed());
        assertEquals(0, repair.conflicts().remainingCount());
        assertEquals(3, repair.conflicts().introducedByEditCount());
        assertEquals(3, repair.conflicts().resolvedCount());
        assertTrue(repair.totalElapsedMs() < 8000, "Repair should complete well under timeout; took " + repair.totalElapsedMs() + " ms");
        assertTrue(repair.status() == AdaptiveRepairSolver.RepairStatus.OPTIMAL
                || repair.status() == AdaptiveRepairSolver.RepairStatus.FEASIBLE);
    }

    @Test
    void manualEditBlocksSingleDivisionMoveOfSynchronizedActivity() {
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY);
        SchoolConfig cfg = makeCfg(Path.of("."), days, 2, 1);

        SchoolClass c7A = new SchoolClass(7, "A");
        Teacher tJN = new Teacher("JN", "J. Nair", 1, 0, false);
        Subject scout = new Subject("SCOUT & GUIDE", SubjectCategory.ACTIVITY, false);
        TeachingAllocation alloc = new TeachingAllocation(1, c7A, tJN, scout, 1, 0);

        ScheduleAssignment syncSa = new ScheduleAssignment(
                c7A, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), tJN, scout, alloc, "scout_std7"
        );
        Schedule baseline = new Schedule(List.of(syncSa));
        AllocationReconciler.ReconciliationResult rec = buildRec(List.of(c7A), List.of(tJN), List.of(scout), List.of(alloc));
        ScheduleEditorService editor = new ScheduleEditorService();
        editor.commitGeneratedResult(new TimetableService.GenerationResult(
                true, null, baseline, rec,
                ScheduleValidator.validate(baseline, rec, cfg, List.of()), cfg, new File("."), null, null, null, null, 0.1,
                null, null, List.of(), null
        ));
        ScheduleEditorService.EditValidationOutcome blocked = editor.validateEdit("7-A", "MONDAY", 1, "TUESDAY", 1, "MOVE");
        assertFalse(blocked.isValid());
        assertTrue(blocked.errors().stream().anyMatch(e -> e.toLowerCase().contains("synchronized")));
    }
}
