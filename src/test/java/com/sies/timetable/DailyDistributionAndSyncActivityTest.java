package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.Loader;
import com.google.ortools.sat.CpSolverStatus;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.exporter.ExcelTimetableExporter;
import com.sies.timetable.exporter.PdfTimetableExporter;
import com.sies.timetable.exporter.StudentTimetableCsvExporter;
import com.sies.timetable.exporter.TeacherTimetableCsvExporter;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;
import org.apache.poi.ss.usermodel.*;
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
import java.nio.file.Paths;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive verification suite for SIES Timetable Generator v1.4.4:
 *   - Requirement A (H12): Exact Daily Theory Subject Distribution (1-5/wk -> max 1/day, 6+/wk -> max 2/day)
 *   - Requirement B (H13): Reusable Standard-Wide Synchronized Activities
 *   - Realistic Standard 6 (6-A, 6-B, 6-C) + Scouts & Guides integration test
 *   - Exporters (Student CSV, Teacher CSV, Excel, PDF), manual edit lock, HTTP API roundtrip
 */
public class DailyDistributionAndSyncActivityTest {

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
                cfg.setTimeLimitSeconds(30);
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
        // Keep H3, H4, H9, H12, H13 active; isolate unrelated rules unless test enables them
        for (String opt : List.of("H1", "H2", "H5", "H6", "H7", "H8", "H10", "H11")) {
            model.setHardConstraintEnabled(opt, false);
        }
        model.setHardConstraintEnabled("H12", true);
        model.setHardConstraintEnabled("H13", true);
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9")) {
            model.setSoftConstraintEnabled(sid, false);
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

    private static void addTeacher(ManualTimetableModel model, String name, String code, Subject subj, List<SchoolClass> classes, int weekly) {
        var t = new ManualTimetableModel.ProfessorEntry(name, code, false);
        t.addAllocation(new ManualTimetableModel.AllocationEntry(subj, classes, weekly));
        model.addProfessor(t);
    }

    private static TeachingAllocation findAlloc(AllocationReconciler.ReconciliationResult rec, SchoolClass sc, Subject subj) {
        return rec.allocations().stream()
                .filter(a -> a.getSchoolClass().equals(sc) && a.getSubject().equals(subj))
                .findFirst().orElseThrow();
    }

    private static void fillDay(List<ScheduleAssignment> out, SchoolConfig cfg, Day day, SchoolClass sc, List<TeachingAllocation> seq) {
        for (int i = 0; i < seq.size(); i++) {
            TeachingAllocation a = seq.get(i);
            Period p = cfg.getPeriods().get(i + 1);
            out.add(new ScheduleAssignment(sc, new TimeSlot(day, p), a.getTeacher(), a.getSubject(), a));
        }
    }

    // =========================================================================
    // REQUIREMENT A: H12 EXACT DAILY THEORY SUBJECT DISTRIBUTION
    // =========================================================================

    @Test
    public void testH12_WeeklyThresholds_1_5_6_8_10_ValidAndInvalidAndAll7Fields(@TempDir Path tempDir) {
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        // 5 days x 6 periods = 30 slots/week
        // Subjects:
        //   Art = 1 (max 1/day)
        //   English = 5 (max 1/day)
        //   Science = 6 (max 2/day)
        //   History = 8 (max 2/day)
        //   Math = 10 (max 2/day, >6)
        // Total = 1 + 5 + 6 + 8 + 10 = 30
        ManualTimetableModel model = createModel(tempDir, 6, 6, Map.of(6, 1),
                days, uniformPeriods(days, 6), uniformBool(days, true), uniformInt(days, 3));
        SchoolClass c6a = model.getGeneratedClasses().get(0);
        Subject art = new Subject("Art", "ART", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("English", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("Science", "SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject hist = new Subject("History", "HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        Subject math = new Subject("Mathematics", "MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        for (Subject s : List.of(art, eng, sci, hist, math)) model.addSubject(s);

        addTeacher(model, "T Art", "T_ART", art, List.of(c6a), 1);
        addTeacher(model, "T Eng", "T_ENG", eng, List.of(c6a), 5);
        addTeacher(model, "T Sci", "T_SCI", sci, List.of(c6a), 6);
        addTeacher(model, "T Hist", "T_HIST", hist, List.of(c6a), 8);
        addTeacher(model, "T Math", "T_MATH", math, List.of(c6a), 10);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        TeachingAllocation aArt = findAlloc(rec, c6a, art);
        TeachingAllocation aEng = findAlloc(rec, c6a, eng);
        TeachingAllocation aSci = findAlloc(rec, c6a, sci);
        TeachingAllocation aHist = findAlloc(rec, c6a, hist);
        TeachingAllocation aMath = findAlloc(rec, c6a, math);

        // Valid schedule: Art=1 (Mon), Eng=1/day, Sci=2,1,1,1,1, Hist=2,2,2,1,1, Math=2,2,2,2,2
        List<ScheduleAssignment> validList = new ArrayList<>();
        fillDay(validList, cfg, Day.MONDAY,    c6a, List.of(aArt, aEng, aSci, aHist, aMath, aMath));
        fillDay(validList, cfg, Day.TUESDAY,   c6a, List.of(aEng, aSci, aSci, aHist, aMath, aMath));
        fillDay(validList, cfg, Day.WEDNESDAY, c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(validList, cfg, Day.THURSDAY,  c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(validList, cfg, Day.FRIDAY,    c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        ScheduleValidator.ScheduleValidationResult vOk = ScheduleValidator.validate(new Schedule(validList), rec, cfg, List.of());
        assertTrue(vOk.allHardConstraintsPassed(), "Valid H12 distribution must pass: " + vOk.getHardViolations());
        assertEquals("PASS", vOk.checks().stream().filter(c -> "H12".equals(c.constraintId())).findFirst().orElseThrow().status());

        // Invalid 1: Two lectures of 5-per-week English on Monday (0 on Tuesday -> H9 stays exact)
        List<ScheduleAssignment> badEngList = new ArrayList<>();
        fillDay(badEngList, cfg, Day.MONDAY,    c6a, List.of(aEng, aEng, aSci, aHist, aMath, aMath));
        fillDay(badEngList, cfg, Day.TUESDAY,   c6a, List.of(aArt, aSci, aSci, aHist, aMath, aMath));
        fillDay(badEngList, cfg, Day.WEDNESDAY, c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(badEngList, cfg, Day.THURSDAY,  c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(badEngList, cfg, Day.FRIDAY,    c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        ScheduleValidator.ScheduleValidationResult vBadEng = ScheduleValidator.validate(new Schedule(badEngList), rec, cfg, List.of());
        assertFalse(vBadEng.allHardConstraintsPassed());
        var engVio = vBadEng.getHardViolations().stream().filter(v -> "H12".equals(v.constraintId())).findFirst().orElseThrow();
        String r = engVio.reason();
        assertTrue(r.contains("Standard 6"), "Must include standard: " + r);
        assertTrue(r.contains("Division A"), "Must include division: " + r);
        assertTrue(r.contains("ENGLISH"), "Must include subject: " + r);
        assertTrue(r.contains("5 weekly"), "Must include weekly count: " + r);
        assertTrue(r.contains("max allowed per day: 1"), "Must include max allowed: " + r);
        assertTrue(r.contains("2 lecture(s)"), "Must include actual count: " + r);
        assertTrue(r.contains("Monday"), "Must include day: " + r);

        // Invalid 2: Three lectures of 6-per-week Science on Monday (and 3 Math on Tuesday -> test 6 and >6!)
        List<ScheduleAssignment> badSciMath = new ArrayList<>();
        fillDay(badSciMath, cfg, Day.MONDAY,    c6a, List.of(aSci, aSci, aSci, aEng, aHist, aMath));
        fillDay(badSciMath, cfg, Day.TUESDAY,   c6a, List.of(aMath, aMath, aMath, aEng, aHist, aArt));
        fillDay(badSciMath, cfg, Day.WEDNESDAY, c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(badSciMath, cfg, Day.THURSDAY,  c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        fillDay(badSciMath, cfg, Day.FRIDAY,    c6a, List.of(aEng, aSci, aHist, aHist, aMath, aMath));
        ScheduleValidator.ScheduleValidationResult vBad6 = ScheduleValidator.validate(new Schedule(badSciMath), rec, cfg, List.of());
        List<ScheduleValidator.ViolationDetail> h12Vios = vBad6.getHardViolations().stream()
                .filter(v -> "H12".equals(v.constraintId())).toList();
        assertEquals(2, h12Vios.size(), "Both 6/wk Science (3 on Mon) and 10/wk Math (3 on Tue) must be rejected: " + h12Vios);
        assertTrue(h12Vios.stream().anyMatch(v -> v.subject().contains("SCIENCE") && v.reason().contains("max allowed per day: 2") && v.reason().contains("3 lecture(s)")));
        assertTrue(h12Vios.stream().anyMatch(v -> v.subject().contains("MATHEMATICS") && v.reason().contains("max allowed per day: 2") && v.reason().contains("3 lecture(s)")));

        // Disabled behavior: disabling H12 permits 2 lectures of 5-per-week English on Monday
        model.setHardConstraintEnabled("H12", false);
        SchoolConfig cfgDisabled = model.buildSchoolConfig();
        ScheduleValidator.ScheduleValidationResult vOff = ScheduleValidator.validate(new Schedule(badEngList), rec, cfgDisabled, List.of());
        assertEquals("DISABLED", vOff.checks().stream().filter(c -> "H12".equals(c.constraintId())).findFirst().orElseThrow().status());
        assertTrue(vOff.allHardConstraintsPassed(), "When H12 is disabled, 2 lectures of 5/wk English on Monday must pass");
    }

    @Test
    public void testH12_PracticalBlocksExempt_DivisionsIndependent_MultipleAllocationsAggregated(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY);
        // 3 days x 4 periods = 12 slots/week across 2 divisions (6-A, 6-B)
        ManualTimetableModel model = createModel(tempDir, 6, 6, Map.of(6, 2),
                days, uniformPeriods(days, 4), uniformBool(days, false), Map.of());
        SchoolClass c6a = model.getGeneratedClasses().get(0);
        SchoolClass c6b = model.getGeneratedClasses().get(1);

        // Two separate teacher allocations for Mathematics in 6-A: 2 + 3 = 5 -> max 1/day (NOT 2!)
        // In 6-B: 3 + 3 = 6 -> max 2/day (independent division counts!)
        Subject math = new Subject("Mathematics", "MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sciLab = new Subject("Science Lab", "SCIENCE LAB", SubjectCategory.LAB, true);
        Subject eng = new Subject("English", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject hist = new Subject("History", "HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        for (Subject s : List.of(math, sciLab, eng, hist)) model.addSubject(s);

        // 6-A total: Math(2+3=5? Wait 3 days -> 5/wk can't fit in 3 days if max 1/day! Use 6-A Math=2+1=3, SciLab=3, Eng=3, Hist=3 = 12)
        // 6-B total: Math=3+3=6, SciLab=3, Eng=2, Hist=1 = 12
        var tm1 = new ManualTimetableModel.ProfessorEntry("Math T1", "TM1", false);
        tm1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6a), 2));
        tm1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6b), 3));
        var tm2 = new ManualTimetableModel.ProfessorEntry("Math T2", "TM2", false);
        tm2.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6a), 1));
        tm2.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6b), 3));
        model.addProfessor(tm1);
        model.addProfessor(tm2);
        addTeacher(model, "Lab TA", "TL_A", sciLab, List.of(c6a), 3);
        addTeacher(model, "Lab TB", "TL_B", sciLab, List.of(c6b), 3);
        addTeacher(model, "Eng TA", "TE_A", eng, List.of(c6a), 3);
        addTeacher(model, "Eng TB", "TE_B", eng, List.of(c6b), 2);
        addTeacher(model, "Hist TA", "TH_A", hist, List.of(c6a), 3);
        addTeacher(model, "Hist TB", "TH_B", hist, List.of(c6b), 1);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        // 6-A Math = 2 + 1 = 3/wk -> max 1/day; 6-A Science Lab = 3/wk (LAB -> EXEMPT from H12!)
        // 6-B Math = 3 + 3 = 6/wk -> max 2/day!
        TeachingAllocation a6aM1 = rec.allocations().stream().filter(a -> a.getSchoolClass().equals(c6a) && a.getTeacher().getCode().equals("TM1")).findFirst().orElseThrow();
        TeachingAllocation a6aM2 = rec.allocations().stream().filter(a -> a.getSchoolClass().equals(c6a) && a.getTeacher().getCode().equals("TM2")).findFirst().orElseThrow();
        TeachingAllocation a6bM1 = rec.allocations().stream().filter(a -> a.getSchoolClass().equals(c6b) && a.getTeacher().getCode().equals("TM1")).findFirst().orElseThrow();
        TeachingAllocation a6bM2 = rec.allocations().stream().filter(a -> a.getSchoolClass().equals(c6b) && a.getTeacher().getCode().equals("TM2")).findFirst().orElseThrow();
        TeachingAllocation a6aLab = findAlloc(rec, c6a, sciLab);
        TeachingAllocation a6bLab = findAlloc(rec, c6b, sciLab);
        TeachingAllocation a6aEng = findAlloc(rec, c6a, eng);
        TeachingAllocation a6bEng = findAlloc(rec, c6b, eng);
        TeachingAllocation a6aHist = findAlloc(rec, c6a, hist);
        TeachingAllocation a6bHist = findAlloc(rec, c6b, hist);

        // Case 1: 6-A puts all 3 Science Lab periods on Monday (must PASS H12 because LAB is exempt!),
        // and 6-B puts 2 Math (TM1 + TM2) on each day (valid because 6-B Math total = 3+3 = 6 -> max 2/day!)
        List<ScheduleAssignment> valid = new ArrayList<>();
        fillDay(valid, cfg, Day.MONDAY,    c6a, List.of(a6aLab, a6aLab, a6aLab, a6aM1));
        fillDay(valid, cfg, Day.TUESDAY,   c6a, List.of(a6aEng, a6aEng, a6aHist, a6aM1)); // Eng=2 on Tue -> wait Eng=3/wk -> max 1! Put 1 each day!
        fillDay(valid, cfg, Day.WEDNESDAY, c6a, List.of(a6aEng, a6aHist, a6aHist, a6aM2));
        valid.clear();
        // Clean valid 6-A: Mon(Lab,Lab,Lab,M1), Tue(Eng,Hist,M1, wait need 3 Eng + 3 Hist + 3 M + 3 Lab across 3 days -> 1 Eng, 1 Hist, 1 M each day!)
        fillDay(valid, cfg, Day.MONDAY,    c6a, List.of(a6aLab, a6aLab, a6aLab, a6aM1));
        fillDay(valid, cfg, Day.TUESDAY,   c6a, List.of(a6aEng, a6aHist, a6aM1, a6aHist)); // Oops put 2 Hist! Fix: put 1 Lab/day? No, we want all 3 Labs on Mon -> then Tue & Wed have 8 slots for Eng(3)+Hist(3)+M(2) -> impossible without 2 on a day!
        // Use 4-period days: put Lab(2)+Eng(1)+Hist(1) on Mon, Lab(1)+M(1)+Eng(1)+Hist(1) on Tue, M(1)+M(1)... wait just construct valid + invalid with 5 slots? Even cleaner: 2-period Lab block on Mon!
        valid.clear();
        fillDay(valid, cfg, Day.MONDAY,    c6a, List.of(a6aLab, a6aLab, a6aEng, a6aM1));
        fillDay(valid, cfg, Day.TUESDAY,   c6a, List.of(a6aLab, a6aEng, a6aHist, a6aM1));
        fillDay(valid, cfg, Day.WEDNESDAY, c6a, List.of(a6aEng, a6aHist, a6aHist, a6aM2));
        // For H12-only check on 6-A Lab(3/wk) all on Monday, test via solver on 5-day week OR check H12 check status directly:
        // Wait: on valid above, let's check both a6a (2 Labs on Mon = EXEMPT!) and a6b (2 Math/day = OK for 6/wk, 2 Math on 6-A Mon = FAIL because 3/wk!)
        // Arrange 6-B avoiding TM1/TM2 clashes with 6-A:
        // 6-A uses TM1 at Mon P4, Tue P4; TM2 at Wed P4
        fillDay(valid, cfg, Day.MONDAY,    c6b, List.of(a6bM1, a6bM2, a6bLab, a6bEng));
        fillDay(valid, cfg, Day.TUESDAY,   c6b, List.of(a6bM1, a6bM2, a6bLab, a6bEng));
        fillDay(valid, cfg, Day.WEDNESDAY, c6b, List.of(a6bM1, a6bM2, a6bLab, a6bHist));
        ScheduleValidator.ScheduleValidationResult vCheck = ScheduleValidator.validate(new Schedule(valid), rec, cfg, List.of());
        // Only Eng(3) on Wed? Wait Tue had Eng+Hist+M1, Wed had Eng+Hist+Hist+M2 -> Hist has 2 on Wed. Check zero H12 violations for LAB & 6-B Math!
        List<ScheduleValidator.ViolationDetail> h12OnValid = vCheck.getHardViolations().stream()
                .filter(v -> "H12".equals(v.constraintId())).toList();
        assertTrue(h12OnValid.stream().noneMatch(v -> v.subject().contains("SCIENCE LAB")), "LAB must be exempt from H12");
        assertTrue(h12OnValid.stream().noneMatch(v -> v.className().contains("6-B") || v.className().contains("VI-B")),
                "6-B Math (3+3=6/wk) must allow 2/day across split allocations: " + h12OnValid);

        // Now force 6-A to put TM1 + TM2 on Monday (same subject Math, different allocations, total 2+1=3/wk -> max 1/day!)
        List<ScheduleAssignment> splitViolation = new ArrayList<>();
        fillDay(splitViolation, cfg, Day.MONDAY,    c6a, List.of(a6aM1, a6aM2, a6aLab, a6aLab));
        fillDay(splitViolation, cfg, Day.TUESDAY,   c6a, List.of(a6aM1, a6aLab, a6aEng, a6aHist));
        fillDay(splitViolation, cfg, Day.WEDNESDAY, c6a, List.of(a6aEng, a6aEng, a6aHist, a6aHist));
        fillDay(splitViolation, cfg, Day.MONDAY,    c6b, List.of(a6bEng, a6bLab, a6bM1, a6bM2));
        fillDay(splitViolation, cfg, Day.TUESDAY,   c6b, List.of(a6bEng, a6bLab, a6bM1, a6bM2));
        fillDay(splitViolation, cfg, Day.WEDNESDAY, c6b, List.of(a6bHist, a6bLab, a6bM1, a6bM2));
        ScheduleValidator.ScheduleValidationResult vSplit = ScheduleValidator.validate(new Schedule(splitViolation), rec, cfg, List.of());
        assertTrue(vSplit.getHardViolations().stream().anyMatch(v ->
                "H12".equals(v.constraintId())
                        && v.subject().contains("MATHEMATICS")
                        && v.reason().contains("3 weekly theory lecture(s) (max allowed per day: 1)")
                        && v.reason().contains("2 lecture(s)")
                        && v.day().equals("Monday")),
                "Multiple allocations of Mathematics in 6-A (2+1=3/wk) must aggregate to max 1/day: " + vSplit.getHardViolations());
        assertTrue(vSplit.getHardViolations().stream().noneMatch(v ->
                "H12".equals(v.constraintId()) && v.className().contains("B")),
                "6-B must remain unaffected (independent division validation)!");

        // Verify direct CP-SAT solver enforces H12 for a 5-day 5/wk subject even with S1 disabled
        List<Day> fiveDays = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY);
        ManualTimetableModel solveM = createModel(tempDir, 6, 6, Map.of(6, 1),
                fiveDays, uniformPeriods(fiveDays, 3), uniformBool(fiveDays, false), Map.of());
        SchoolClass cs = solveM.getGeneratedClasses().get(0);
        Subject mSub = new Subject("Math", "MATH", SubjectCategory.CORE_ACADEMIC, false);
        Subject eSub = new Subject("Eng", "ENG", SubjectCategory.CORE_ACADEMIC, false);
        Subject pSub = new Subject("Chem Lab", "CHEM LAB", SubjectCategory.LAB, true);
        Subject sSub = new Subject("Social", "SOCIAL", SubjectCategory.CORE_ACADEMIC, false);
        for (Subject s : List.of(mSub, eSub, pSub, sSub)) solveM.addSubject(s);
        // 2 + 3 = 5 Math across 2 teachers (must hit exactly 1/day!), 5 Eng, 2 Chem Lab (may share 1 day!), 3 Social = 15
        var tA = new ManualTimetableModel.ProfessorEntry("TA", "TA", false);
        tA.addAllocation(new ManualTimetableModel.AllocationEntry(mSub, List.of(cs), 2));
        var tB = new ManualTimetableModel.ProfessorEntry("TB", "TB", false);
        tB.addAllocation(new ManualTimetableModel.AllocationEntry(mSub, List.of(cs), 3));
        solveM.addProfessor(tA);
        solveM.addProfessor(tB);
        addTeacher(solveM, "TE", "TE", eSub, List.of(cs), 5);
        addTeacher(solveM, "TL", "TL", pSub, List.of(cs), 2);
        addTeacher(solveM, "TS", "TS", sSub, List.of(cs), 3);
        SchoolConfig solveCfg = solveM.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult solveRec = solveM.toReconciliationResult(solveCfg);
        CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(solveRec, solveCfg);
        ScheduleValidator.ScheduleValidationResult solvedVal = ScheduleValidator.validate(solved.schedule(), solveRec, solveCfg, List.of());
        assertTrue(solvedVal.allHardConstraintsPassed(), "Solver must enforce H12 with S1 off: " + solvedVal.getHardViolations());
        for (Day d : fiveDays) {
            long mathCount = solved.schedule().getAssignmentsForClassAndDay(cs, d).stream()
                    .filter(a -> a.subject().getNormalizedName().equals("MATH")).count();
            assertEquals(1, mathCount, "Split-allocation 5/wk Math must have exactly 1 lecture on " + d);
        }
    }

    // =========================================================================
    // REQUIREMENT B: H13 STANDARD-WIDE SYNCHRONIZED ACTIVITIES
    // =========================================================================

    @Test
    public void testH13_AllValidationRejectionCases_MissingDiv_Mismatch_Overlap_Instructor_Facility_Independence(@TempDir Path tempDir) {
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY);
        // 3 days x 3 periods = 9 slots/week across Std 6 (A, B, C) and Std 7 (A)
        ManualTimetableModel model = createModel(tempDir, 6, 7, Map.of(6, 3, 7, 1),
                days, uniformPeriods(days, 3), uniformBool(days, false), Map.of());
        SchoolClass c6a = model.getGeneratedClasses().get(0);
        SchoolClass c6b = model.getGeneratedClasses().get(1);
        SchoolClass c6c = model.getGeneratedClasses().get(2);
        SchoolClass c7a = model.getGeneratedClasses().get(3);

        Subject math = new Subject("Math", "MATH", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("English", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject lab = new Subject("Science Lab", "SCIENCE LAB", SubjectCategory.LAB, true);
        for (Subject s : List.of(math, eng, lab)) model.addSubject(s);

        // Shared activity instructor SG1 + facility "Main Ground"
        var sgTeacher = new ManualTimetableModel.ProfessorEntry("Scout Master", "SG1", false);
        sgTeacher.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c7a), 1));
        model.addProfessor(sgTeacher);
        addTeacher(model, "M6A", "M6A", math, List.of(c6a), 3);
        addTeacher(model, "E6A", "E6A", eng, List.of(c6a), 2);
        addTeacher(model, "L6A", "L6A", lab, List.of(c6a), 2);
        addTeacher(model, "M6B", "M6B", math, List.of(c6b), 3);
        addTeacher(model, "E6B", "E6B", eng, List.of(c6b), 2);
        addTeacher(model, "L6B", "L6B", lab, List.of(c6b), 2);
        addTeacher(model, "M6C", "M6C", math, List.of(c6c), 3);
        addTeacher(model, "E6C", "E6C", eng, List.of(c6c), 2);
        addTeacher(model, "L6C", "L6C", lab, List.of(c6c), 2);
        addTeacher(model, "E7A", "E7A", eng, List.of(c7a), 6); // 6+1 = 7 + 2 sync? No, Std 7 has NO sync -> give 8 regular!
        addTeacher(model, "L7A", "L7A", lab, List.of(c7a), 2);

        SynchronizedActivity scouts = new SynchronizedActivity(
                "scouts_std6", "Scouts & Guides", 6, true, List.of(),
                1, 2, List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY), List.of(1, 2),
                "SG1", Map.of(), "Main Ground", true
        );
        model.addSynchronizedActivity(scouts);
        // Note: Std 6 needs 7 reg + 2 sync = 9; Std 7 needs 9 reg + 0 sync = 9!
        // Override InputValidator check via SchoolConfig directly for synthetic tests
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        Teacher tSg = rec.teachers().stream().filter(t -> t.getCode().equals("SG1")).findFirst().orElseThrow();
        Subject syncSubj = scouts.toSubject();

        // Helper to build a baseline VALID synchronized schedule (Scouts Mon P1-P2 for 6-A, 6-B, 6-C; Std 7 completely independent)
        java.util.function.Supplier<List<ScheduleAssignment>> makeValid = () -> {
            List<ScheduleAssignment> list = new ArrayList<>();
            Period p1 = cfg.getPeriods().get(1), p2 = cfg.getPeriods().get(2), p3 = cfg.getPeriods().get(3);
            for (SchoolClass sc : List.of(c6a, c6b, c6c)) {
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), tSg, syncSubj, null, scouts.getId()));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p2), tSg, syncSubj, null, scouts.getId()));
                TeachingAllocation m = findAlloc(rec, sc, math);
                TeachingAllocation e = findAlloc(rec, sc, eng);
                TeachingAllocation l = findAlloc(rec, sc, lab);
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p3), m.getTeacher(), math, m));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p1), m.getTeacher(), math, m));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p2), e.getTeacher(), eng, e));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p3), l.getTeacher(), lab, l));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p1), m.getTeacher(), math, m));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p2), e.getTeacher(), eng, e));
                list.add(new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p3), l.getTeacher(), lab, l));
            }
            // Std 7 regular schedule: SG1 teaches Math at Wed P3 (NO clash with Mon P1-P2!)
            TeachingAllocation m7 = findAlloc(rec, c7a, math);
            TeachingAllocation e7 = findAlloc(rec, c7a, eng);
            TeachingAllocation l7 = findAlloc(rec, c7a, lab);
            fillDay(list, cfg, Day.MONDAY,    c7a, List.of(e7, e7, l7));
            fillDay(list, cfg, Day.TUESDAY,   c7a, List.of(e7, e7, l7));
            fillDay(list, cfg, Day.WEDNESDAY, c7a, List.of(e7, e7, m7));
            return list;
        };

        // 1. Valid 3-division synchronization passes H3, H4, H9, H12, H13!
        ScheduleValidator.ScheduleValidationResult vOk = ScheduleValidator.validate(new Schedule(makeValid.get()), rec, cfg, List.of());
        assertTrue(vOk.allHardConstraintsPassed(), "Valid 3-div sync must pass (Std 7 independent): " + vOk.getHardViolations());
        assertEquals("PASS", vOk.checks().stream().filter(c -> "H13".equals(c.constraintId())).findFirst().orElseThrow().status());

        // 2. Missing division (remove 6-C's Scouts & Guides) -> MUST FAIL H13
        List<ScheduleAssignment> missingDiv = makeValid.get().stream()
                .filter(a -> !(a.schoolClass().equals(c6c) && a.isSynchronizedActivity())).collect(Collectors.toList());
        assertTrue(ScheduleValidator.validate(new Schedule(missingDiv), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId())), "Missing division must fail H13");

        // 3. Different day (6-C Scouts on Tuesday P1-P2 instead of Monday P1-P2) -> MUST FAIL H13
        List<ScheduleAssignment> diffDay = makeValid.get().stream()
                .map(a -> (a.schoolClass().equals(c6c) && a.isSynchronizedActivity())
                        ? new ScheduleAssignment(c6c, new TimeSlot(Day.TUESDAY, a.getPeriod()), tSg, syncSubj, null, scouts.getId())
                        : a)
                .toList();
        assertTrue(ScheduleValidator.validate(new Schedule(diffDay), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Time Mismatch")),
                "Different days must fail H13");

        // 4. Different start time (6-C Scouts on Monday P2-P3 instead of P1-P2) -> MUST FAIL H13
        List<ScheduleAssignment> diffStart = makeValid.get().stream()
                .map(a -> (a.schoolClass().equals(c6c) && a.isSynchronizedActivity())
                        ? new ScheduleAssignment(c6c, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(a.getPeriodIndex() + 1)), tSg, syncSubj, null, scouts.getId())
                        : a)
                .toList();
        assertTrue(ScheduleValidator.validate(new Schedule(diffStart), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Time Mismatch")),
                "Different start times must fail H13");

        // 5. Different duration (remove 6-C's Monday P2 -> duration 1 instead of 2) -> MUST FAIL H13
        List<ScheduleAssignment> diffDur = makeValid.get().stream()
                .filter(a -> !(a.schoolClass().equals(c6c) && a.isSynchronizedActivity() && a.getPeriodIndex() == 2))
                .toList();
        assertTrue(ScheduleValidator.validate(new Schedule(diffDur), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Duration")),
                "Different durations must fail H13");

        // 6. Conflicting theory lecture occupying 6-A Mon P1 alongside Scouts (raw overlap list!) -> MUST FAIL H13 & H3
        List<ScheduleAssignment> theoryOverlap = makeValid.get();
        TeachingAllocation m6a = findAlloc(rec, c6a, math);
        theoryOverlap.add(new ScheduleAssignment(c6a, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), m6a.getTeacher(), math, m6a));
        var vTheoryOvl = ScheduleValidator.validate(new Schedule(theoryOverlap), rec, cfg, List.of());
        assertTrue(vTheoryOvl.getHardViolations().stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Overlap")),
                "Conflicting theory lecture must fail H13");
        assertTrue(vTheoryOvl.getHardViolations().stream().anyMatch(v -> "H3".equals(v.constraintId())),
                "Conflicting theory lecture must also fail H3");

        // 7. Conflicting practical session occupying 6-B Mon P2 alongside Scouts -> MUST FAIL H13
        List<ScheduleAssignment> labOverlap = makeValid.get();
        TeachingAllocation l6b = findAlloc(rec, c6b, lab);
        labOverlap.add(new ScheduleAssignment(c6b, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(2)), l6b.getTeacher(), lab, l6b));
        assertTrue(ScheduleValidator.validate(new Schedule(labOverlap), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Overlap")),
                "Conflicting practical session must fail H13");

        // 8. Shared instructor conflict (SG1 teaches Std 7 Math on Mon P1 while leading Std 6 Scouts Mon P1!) -> MUST FAIL H4
        List<ScheduleAssignment> instClash = makeValid.get().stream()
                .map(a -> {
                    if (a.schoolClass().equals(c7a) && a.getDay() == Day.WEDNESDAY && a.getPeriodIndex() == 3) {
                        return new ScheduleAssignment(c7a, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), a.teacher(), a.subject(), a.allocation());
                    }
                    if (a.schoolClass().equals(c7a) && a.getDay() == Day.MONDAY && a.getPeriodIndex() == 1) {
                        return new ScheduleAssignment(c7a, new TimeSlot(Day.WEDNESDAY, cfg.getPeriods().get(3)), a.teacher(), a.subject(), a.allocation());
                    }
                    return a;
                })
                .toList();
        assertTrue(ScheduleValidator.validate(new Schedule(instClash), rec, cfg, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H4".equals(v.constraintId()) && v.teacher().contains("SG1")),
                "Shared instructor double-booking (sync + regular) must fail H4");

        // 9. Facility conflict: two distinct activities sharing "Main Ground" at Mon P1-P2 -> MUST FAIL H13
        SynchronizedActivity drill7 = new SynchronizedActivity(
                "drill_std7", "Morning Drill", 7, true, List.of(),
                1, 2, List.of(Day.MONDAY), List.of(1),
                null, Map.of(), "Main Ground", true
        );
        model.addSynchronizedActivity(drill7);
        SchoolConfig cfgFac = model.buildSchoolConfig();
        List<ScheduleAssignment> facClash = makeValid.get();
        facClash.add(new ScheduleAssignment(c7a, new TimeSlot(Day.MONDAY, cfgFac.getPeriods().get(1)), drill7.createSyntheticTeacher(), drill7.toSubject(), null, drill7.getId()));
        facClash.add(new ScheduleAssignment(c7a, new TimeSlot(Day.MONDAY, cfgFac.getPeriods().get(2)), drill7.createSyntheticTeacher(), drill7.toSubject(), null, drill7.getId()));
        assertTrue(ScheduleValidator.validate(new Schedule(facClash), rec, cfgFac, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Facility")),
                "Facility conflict between two synchronized activities must fail H13");

        // 10. Specific-division participation (only 6-A and 6-B, NOT 6-C!) -> assigning 6-C fails H13
        model.clearSynchronizedActivities();
        SynchronizedActivity subsetAct = new SynchronizedActivity(
                "club_ab", "Robotics Club", 6, false, List.of("6-A", "6-B"),
                1, 1, List.of(Day.MONDAY), List.of(1),
                null, Map.of("6-A", "M6A", "6-B", "M6B"), null, true
        );
        model.addSynchronizedActivity(subsetAct);
        SchoolConfig cfgSub = model.buildSchoolConfig();
        // Verify resolved classes are strictly 6-A and 6-B
        List<SchoolClass> subParts = subsetAct.resolveParticipatingClasses(rec.classes());
        assertEquals(2, subParts.size());
        assertFalse(subParts.contains(c6c));
        // Assigning 6-C triggers Non-Participating Division error
        List<ScheduleAssignment> badMember = new ArrayList<>();
        Teacher tM6a = rec.teachers().stream().filter(t -> t.getCode().equals("M6A")).findFirst().orElseThrow();
        Teacher tM6b = rec.teachers().stream().filter(t -> t.getCode().equals("M6B")).findFirst().orElseThrow();
        badMember.add(new ScheduleAssignment(c6a, new TimeSlot(Day.MONDAY, cfgSub.getPeriods().get(1)), tM6a, subsetAct.toSubject(), null, subsetAct.getId()));
        badMember.add(new ScheduleAssignment(c6b, new TimeSlot(Day.MONDAY, cfgSub.getPeriods().get(1)), tM6b, subsetAct.toSubject(), null, subsetAct.getId()));
        badMember.add(new ScheduleAssignment(c6c, new TimeSlot(Day.MONDAY, cfgSub.getPeriods().get(1)), subsetAct.createSyntheticTeacher(), subsetAct.toSubject(), null, subsetAct.getId()));
        assertTrue(ScheduleValidator.validate(new Schedule(badMember), rec, cfgSub, List.of()).getHardViolations()
                .stream().anyMatch(v -> "H13".equals(v.constraintId()) && v.constraintName().contains("Non-Participating")),
                "Assigning non-participating division 6-C must fail H13");
    }

    @Test
    public void testH13_UnschedulableMandatoryActivityProducesClearDiagnostics(@TempDir Path tempDir) {
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY);
        ManualTimetableModel model = createModel(tempDir, 6, 6, Map.of(6, 2),
                days, uniformPeriods(days, 2), uniformBool(days, true), uniformInt(days, 1));
        SchoolClass c6a = model.getGeneratedClasses().get(0);
        SchoolClass c6b = model.getGeneratedClasses().get(1);
        Subject eng = new Subject("English", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(eng);
        addTeacher(model, "TE1", "TE1", eng, List.of(c6a), 2);
        addTeacher(model, "TE2", "TE2", eng, List.of(c6b), 2);

        // Mandatory activity requiring duration 2 on a day whose recess is after Period 1 -> ZERO valid start windows!
        SynchronizedActivity impossible = new SynchronizedActivity(
                "imp_act", "Combined Camp", 6, true, List.of(),
                1, 2, List.of(Day.MONDAY), List.of(1),
                "UNKNOWN_T", Map.of(), "Hall", true
        );
        model.addSynchronizedActivity(impossible);
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        List<InputValidator.ValidationCheckResult> checks = InputValidator.validate(rec, cfg);
        assertTrue(checks.stream().anyMatch(c -> "FAIL".equals(c.status()) && c.category().startsWith("H13_Activity_Window")),
                "InputValidator must report H13 window capacity failure: " + checks);
        assertTrue(checks.stream().anyMatch(c -> "FAIL".equals(c.status()) && c.category().startsWith("H13_Activity_Unknown_Instructor")),
                "InputValidator must report unknown instructor failure: " + checks);
    }

    // =========================================================================
    // REALISTIC INTEGRATION TEST (§12): STD 6 (A, B, C) + SCOUTS & GUIDES
    // =========================================================================

    @Test
    public void testRealisticIntegration_Std6_ABC_ScoutsAndGuides_Exports_And_EditLock(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();

        // Mon-Fri: 7 periods (recess after P4), Sat: 3 periods (no recess) => 38 slots/week
        List<Day> days = List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY, Day.SATURDAY);
        Map<Day, Integer> dp = new EnumMap<>(Day.class);
        Map<Day, Boolean> ro = new EnumMap<>(Day.class);
        Map<Day, Integer> rp = new EnumMap<>(Day.class);
        for (Day d : List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY)) {
            dp.put(d, 7);
            ro.put(d, true);
            rp.put(d, 4);
        }
        dp.put(Day.SATURDAY, 3);
        ro.put(Day.SATURDAY, false);

        ManualTimetableModel model = createModel(tempDir, 6, 6, Map.of(6, 3), days, dp, ro, rp);
        // Enable realistic hard constraints + all soft objectives
        model.setHardConstraintEnabled("H1", true);
        model.setHardConstraintEnabled("H2", true);
        model.setHardConstraintEnabled("H5", true);
        model.setHardConstraintEnabled("H11", true);
        model.setHardConstraintEnabled("H12", true);
        model.setHardConstraintEnabled("H13", true);
        model.setS7ConsecutiveMode(SchoolConfig.S7_MODE_SOFT);
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9")) {
            model.setSoftConstraintEnabled(sid, true);
        }
        model.setLinguisticSubjects(List.of("ENGLISH", "HINDI", "MARATHI"));

        SchoolClass c6a = model.getGeneratedClasses().get(0);
        SchoolClass c6b = model.getGeneratedClasses().get(1);
        SchoolClass c6c = model.getGeneratedClasses().get(2);
        List<SchoolClass> std6All = List.of(c6a, c6b, c6c);

        // Regular subjects summing to 36 + 2 (Scouts & Guides synchronized) = 38 periods/week!
        Subject math = new Subject("Mathematics", "MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject eng = new Subject("English", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject sci = new Subject("Science", "SCIENCE", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject hindi = new Subject("Hindi", "HINDI", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject marathi = new Subject("Marathi", "MARATHI", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject hist = new Subject("History", "HISTORY", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject geo = new Subject("Geography", "GEOGRAPHY", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject comp = new Subject("Computer", "COMPUTER", SubjectCategory.LAB, true, false);
        Subject gk = new Subject("General Knowledge", "GENERAL KNOWLEDGE", SubjectCategory.CORE_ACADEMIC, false, false);
        for (Subject s : List.of(math, eng, sci, hindi, marathi, hist, geo, comp, gk)) model.addSubject(s);

        // Per-division counts: Math(6), Sci(6), Eng(5), Hindi(4), Marathi(3), Hist(3), Geo(3), Comp(2 LAB), GK(4) = 36
        var tMath1 = new ManualTimetableModel.ProfessorEntry("R. Iyer", "RI01", false);
        tMath1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6a, c6b), 6));
        model.addProfessor(tMath1);
        var tMath2 = new ManualTimetableModel.ProfessorEntry("S. Nair", "SN02", false);
        tMath2.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c6c), 6));
        model.addProfessor(tMath2);

        var tSci = new ManualTimetableModel.ProfessorEntry("A. Kulkarni", "AK03", false);
        tSci.addAllocation(new ManualTimetableModel.AllocationEntry(sci, std6All, 6));
        model.addProfessor(tSci);

        var tEng = new ManualTimetableModel.ProfessorEntry("P. Menon", "PM04", false);
        tEng.addAllocation(new ManualTimetableModel.AllocationEntry(eng, std6All, 5));
        model.addProfessor(tEng);

        var tHin = new ManualTimetableModel.ProfessorEntry("K. Sharma", "KS05", false);
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, std6All, 4));
        model.addProfessor(tHin);

        var tMar = new ManualTimetableModel.ProfessorEntry("M. Deshmukh", "MD06", false);
        tMar.addAllocation(new ManualTimetableModel.AllocationEntry(marathi, std6All, 3));
        model.addProfessor(tMar);

        var tHist = new ManualTimetableModel.ProfessorEntry("V. Joshi", "VJ07", false);
        tHist.addAllocation(new ManualTimetableModel.AllocationEntry(hist, std6All, 3));
        model.addProfessor(tHist);

        var tGeo = new ManualTimetableModel.ProfessorEntry("N. Patil", "NP08", false);
        tGeo.addAllocation(new ManualTimetableModel.AllocationEntry(geo, std6All, 3));
        model.addProfessor(tGeo);

        var tComp = new ManualTimetableModel.ProfessorEntry("D. Rao", "DR09", false);
        tComp.addAllocation(new ManualTimetableModel.AllocationEntry(comp, std6All, 2));
        model.addProfessor(tComp);

        var tGk = new ManualTimetableModel.ProfessorEntry("R. Verma", "RV10", false);
        tGk.addAllocation(new ManualTimetableModel.AllocationEntry(gk, std6All, 4));
        model.addProfessor(tGk);

        // Class teachers
        tEng.setClassTeacherOf(c6a);
        tHin.setClassTeacherOf(c6b);
        tMath2.setClassTeacherOf(c6c);

        // Dedicated Scout Master instructing all 3 divisions simultaneously at Main Ground
        var tScout = new ManualTimetableModel.ProfessorEntry("G. Thakur", "SG11", false);
        model.addProfessor(tScout);

        SynchronizedActivity scouts = new SynchronizedActivity(
                "scouts_guides_std6", "Scouts & Guides", 6, true, List.of(),
                1, 2, List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY, Day.THURSDAY, Day.FRIDAY),
                List.of(1, 2, 3, 5, 6),
                "SG11", Map.of(), "Main Ground", true
        );
        model.addSynchronizedActivity(scouts);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        List<InputValidator.ValidationCheckResult> preChecks = InputValidator.validate(rec, cfg);
        assertTrue(preChecks.stream().noneMatch(c -> "FAIL".equals(c.status())),
                "Realistic Std 6 fixture must pass pre-solve validation: " + preChecks.stream().filter(c -> "FAIL".equals(c.status())).toList());

        CpSatTimetableSolver.SolverResult result = CpSatTimetableSolver.solve(rec, cfg);
        assertTrue(result.status() == CpSolverStatus.OPTIMAL || result.status() == CpSolverStatus.FEASIBLE,
                "Expected OPTIMAL or FEASIBLE, got " + result.status());

        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(result.schedule(), rec, cfg, List.of());
        assertTrue(val.allHardConstraintsPassed(), "All H1-H13 hard constraints must pass: " + val.getHardViolations());
        assertEquals(0, val.getHardViolations().size());

        // Verify Scouts & Guides is identical across 6-A, 6-B, 6-C
        Set<String> scoutSlots = new LinkedHashSet<>();
        for (SchoolClass sc : std6All) {
            List<ScheduleAssignment> scSync = result.schedule().getAssignmentsForClass(sc).stream()
                    .filter(ScheduleAssignment::isSynchronizedActivity).toList();
            assertEquals(2, scSync.size(), "Each Std 6 division must get 2 periods of Scouts & Guides");
            String sig = scSync.stream()
                    .sorted(Comparator.comparing(ScheduleAssignment::getDay).thenComparingInt(ScheduleAssignment::getPeriodIndex))
                    .map(a -> a.getDay().name() + ":P" + a.getPeriodIndex())
                    .collect(Collectors.joining(","));
            scoutSlots.add(sig);
        }
        assertEquals(1, scoutSlots.size(), "6-A, 6-B, 6-C must attend Scouts & Guides at identical day & period(s): " + scoutSlots);

        // Verify H12 exact daily limits across every division & theory subject
        for (SchoolClass sc : std6All) {
            for (Day d : days) {
                Map<String, Long> cnt = result.schedule().getAssignmentsForClassAndDay(sc, d).stream()
                        .filter(a -> !a.isSynchronizedActivity() && cfg.isRegularTheorySubject(a.subject()))
                        .collect(Collectors.groupingBy(a -> a.subject().getNormalizedName(), Collectors.counting()));
                for (Map.Entry<String, Long> ce : cnt.entrySet()) {
                    int weekly = rec.allocations().stream()
                            .filter(a -> a.getSchoolClass().equals(sc) && a.getSubject().getNormalizedName().equals(ce.getKey()))
                            .mapToInt(TeachingAllocation::getPeriodCount).sum();
                    int limit = weekly <= 5 ? 1 : 2;
                    assertTrue(ce.getValue() <= limit,
                            String.format("%s %s on %s: %d > %d (weekly=%d)", sc.getDisplayName(), ce.getKey(), d, ce.getValue(), limit, weekly));
                }
            }
        }

        // Verify ALL 4 EXPORTERS preserve Scouts & Guides cleanly
        Path exportDir = tempDir.resolve("exports");
        String studentCsv = exportDir.resolve("student_timetables.csv").toString();
        String teacherCsv = exportDir.resolve("teacher_timetables.csv").toString();
        String excelPath = exportDir.resolve("timetable.xlsx").toString();
        StudentTimetableCsvExporter.export(result.schedule(), rec, cfg, studentCsv);
        TeacherTimetableCsvExporter.export(result.schedule(), rec, cfg, teacherCsv);
        ExcelTimetableExporter.export(result.schedule(), rec, val, cfg, excelPath);
        List<File> pdfs = PdfTimetableExporter.exportAllClasses(result.schedule(), rec, cfg, exportDir.resolve("pdf").toFile());

        String sCsvContent = Files.readString(Paths.get(studentCsv));
        assertTrue(sCsvContent.toUpperCase().contains("SCOUTS & GUIDES") && sCsvContent.contains("SYNC/SG11"),
                "Student CSV must preserve synchronized activity");
        String tCsvContent = Files.readString(Paths.get(teacherCsv));
        assertTrue(tCsvContent.toUpperCase().contains("SCOUTS & GUIDES") && tCsvContent.contains("[SYNC]") && tCsvContent.contains(" & "),
                "Teacher CSV must show combined synchronized divisions for SG11");

        try (Workbook wb = new XSSFWorkbook(new FileInputStream(excelPath))) {
            boolean foundSync = false;
            for (Sheet sheet : wb) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING && cell.getStringCellValue().toUpperCase().contains("SCOUTS & GUIDES")) {
                            foundSync = true;
                        }
                    }
                }
            }
            assertTrue(foundSync, "Excel export must preserve Scouts & Guides");
        }
        assertEquals(3, pdfs.size(), "PDF export must produce 3 individual class timetables");
        for (File pf : pdfs) assertTrue(pf.length() > 1024, "Generated PDF must be non-empty: " + pf);

        // Verify ScheduleEditorService blocks moving a synchronized activity slot for a single division
        ScheduleAssignment firstScout = result.schedule().getAssignmentsForClass(c6a).stream()
                .filter(ScheduleAssignment::isSynchronizedActivity).findFirst().orElseThrow();
        ScheduleAssignment otherSlot = result.schedule().getAssignmentsForClass(c6a).stream()
                .filter(a -> !a.isSynchronizedActivity()).findFirst().orElseThrow();
        ScheduleEditorService editor = new ScheduleEditorService();
        try {
            editor.setLatestResult(new TimetableService.GenerationResult(
                    true, null, result.schedule(), rec, val, cfg, tempDir.toFile(),
                    new File(excelPath), new File(studentCsv), new File(teacherCsv),
                    exportDir.resolve("pdf").toFile(), result.solveTimeSeconds()
            ));
            ScheduleEditorService.EditValidationOutcome swapAttempt = editor.validateSwapEdit(
                    c6a.getCanonicalName(),
                    firstScout.getDay().name(), firstScout.getPeriodIndex(),
                    otherSlot.getDay().name(), otherSlot.getPeriodIndex()
            );
            assertFalse(swapAttempt.isValid(), "Single-division edit touching synchronized activity must be rejected");
            assertTrue(swapAttempt.errors().stream().anyMatch(e -> e.toLowerCase().contains("synchronized")),
                    "Error message must explain synchronized activity lock: " + swapAttempt.errors());
        } finally {
            editor.shutdown();
        }

        // Write formatted sample markdown for V1.4.4_RELEASE_REPORT.md
        StringBuilder md = new StringBuilder();
        md.append("# Standard 6 Realistic Integration Test Sample (v1.4.4)\n\n");
        md.append("- **Solver Status:** ").append(result.status().name()).append("\n");
        md.append("- **Execution Time:** ").append(String.format(Locale.ROOT, "%.2f", result.solveTimeSeconds())).append(" s\n");
        md.append("- **Total Hard Violations:** ").append(val.getHardViolations().size()).append("\n");
        md.append("- **Total Soft Penalty:** ").append(val.totalSoftPenalty()).append("\n");
        md.append("- **Objective Value:** ").append(Math.round(result.objectiveValue())).append("\n");
        md.append("- **Scouts & Guides Synchronized Slot(s):** `").append(scoutSlots.iterator().next()).append("`\n\n");
        for (ScheduleValidator.ConstraintCheck cc : val.checks()) {
            md.append(String.format("- `%s` %s: **%s** (violations=%d, penalty=%d)\n",
                    cc.constraintId(), cc.name(), cc.status(), cc.violationCount(), cc.penaltyScore()));
        }
        for (SchoolClass sc : std6All) {
            md.append("\n## Class ").append(sc.getDisplayName()).append("\n\n");
            md.append("| Day | P1 | P2 | P3 | P4 | P5 | P6 | P7 |\n");
            md.append("|---|---|---|---|---|---|---|---|\n");
            for (Day d : days) {
                md.append("| ").append(d.getDisplayName());
                for (int p = 1; p <= 7; p++) {
                    if (p > cfg.getDailyPeriods(d)) {
                        md.append(" | —");
                        continue;
                    }
                    ScheduleAssignment a = result.schedule().getAssignment(sc, d, cfg.getPeriods().get(p));
                    if (a == null) {
                        md.append(" | FREE");
                    } else if (a.isSynchronizedActivity()) {
                        md.append(" | **").append(a.subject().getName()).append(" [SYNC]**");
                    } else {
                        md.append(" | ").append(a.subject().getName()).append(" (").append(a.teacher().getCode()).append(")");
                    }
                }
                md.append(" |\n");
            }
        }
        Files.createDirectories(Paths.get("target"));
        Files.writeString(Paths.get("target/v144_std6_integration_sample.md"), md.toString(), StandardCharsets.UTF_8);
    }

    // =========================================================================
    // HTTP API ROUNDTRIP: /api/health, /api/constraints, /api/setup/model
    // =========================================================================

    @Test
    public void testHttpApi_V144_HealthConstraintsAndSynchronizedActivitiesRoundtrip(@TempDir Path tempDir) throws Exception {
        File cfgFile = tempDir.resolve("api-v144.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(cfgFile);
        server.start();
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            String base = server.getBaseUrl();

            // 1. Health reports 1.4.4
            var hResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, hResp.statusCode());
            assertEquals("1.4.4", MAPPER.readTree(hResp.body()).get("apiVersion").asText());

            // 2. Constraints exposes H12 & H13 enabled by default
            var cResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/constraints")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cResp.statusCode());
            JsonNode cJson = MAPPER.readTree(cResp.body()).get("constraints").get("hardConstraints");
            assertTrue(cJson.get("H12").get("enabled").asBoolean());
            assertTrue(cJson.get("H13").get("enabled").asBoolean());

            // 3. Toggling H12 & H13 persists to YAML cleanly
            String toggleJson = """
                    {"hardConstraints":{"H12":{"enabled":false},"H13":{"enabled":true}}}
                    """;
            var tResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(toggleJson)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, tResp.statusCode());
            assertFalse(MAPPER.readTree(tResp.body()).get("constraints").get("hardConstraints").get("H12").get("enabled").asBoolean());
            SchoolConfig reloaded = SchoolConfig.load(cfgFile.getAbsolutePath());
            assertFalse(reloaded.isHardConstraintEnabled("H12"));
            assertTrue(reloaded.isHardConstraintEnabled("H13"));

            // 4. GET /api/setup/model exposes synchronizedActivities array
            var mResp = client.send(HttpRequest.newBuilder(URI.create(base + "/api/setup/model")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mResp.statusCode());
            JsonNode modelNode = MAPPER.readTree(mResp.body()).get("model");
            assertTrue(modelNode.has("synchronizedActivities"));
            assertTrue(modelNode.get("synchronizedActivities").isArray());
        } finally {
            server.stop(0);
        }
    }
}
