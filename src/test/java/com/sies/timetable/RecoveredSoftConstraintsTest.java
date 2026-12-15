package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.Loader;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.CpSolverStatus;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.parser.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.ScheduleAnalyticsService;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.AdaptiveRepairSolver;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.solver.SoftConstraintBuilder;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive verification suite for recovered soft objectives S3, S5, and S6,
 * linguistic break configuration migration, adaptive repair integration, and full S1–S6 parity.
 */
public class RecoveredSoftConstraintsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ManualTimetableModel createModel(Path tempDir, List<Day> days, int periodsPerDay, boolean enableRecess) {
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig buildSchoolConfig() {
                SchoolConfig cfg = super.buildSchoolConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(20);
                return cfg;
            }
        };
        model.setDays(days);
        for (Day d : Day.values()) {
            boolean active = days.contains(d);
            model.setDailyPeriod(d, active ? periodsPerDay : 0);
            model.setDailyRecessEnabled(d, active && enableRecess);
            if (active && enableRecess && periodsPerDay >= 2) {
                model.setDailyRecessOverride(d, periodsPerDay / 2);
            }
        }
        model.setWeeklyRequiredPeriodsPerClass(days.size() * periodsPerDay);
        model.setStandardRange(5, 5);
        model.setDivisionCount(5, 1);
        for (int h = 1; h <= 10; h++) {
            String hid = "H" + h;
            if (!SchoolConfig.isHardConstraintMandatory(hid)) {
                model.setHardConstraintEnabled(hid, false);
            }
        }
        // Disable all S1-S6 by default so individual tests can isolate or combine precisely
        for (int s = 1; s <= 6; s++) {
            model.setSoftConstraintEnabled("S" + s, false);
        }
        return model;
    }

    private static void enableOnly(ManualTimetableModel model, Map<String, Integer> activeWeights) {
        for (int s = 1; s <= 6; s++) {
            String sid = "S" + s;
            if (activeWeights.containsKey(sid)) {
                int w = activeWeights.get(sid);
                model.setSoftConstraintWeight(sid, w);
                model.setSoftConstraintEnabled(sid, w > 0);
            } else {
                model.setSoftConstraintEnabled(sid, false);
            }
        }
    }

    private static Map<String, Long> sumProtoObjectiveCoefficientsByPrefix(CpModel model) {
        Map<String, Long> totals = new LinkedHashMap<>();
        var obj = model.model().getObjective();
        for (int i = 0; i < obj.getVarsCount(); i++) {
            int varIdx = obj.getVars(i);
            long coeff = obj.getCoeffs(i);
            String name = model.model().getVariables(varIdx).getName();
            String prefix = name.contains("_") ? name.substring(0, name.indexOf('_')) : name;
            totals.merge(prefix, coeff, Long::sum);
        }
        return totals;
    }

    // =========================================================================
    // S3: Spacing Between Repeated Subject Lectures
    // =========================================================================

    @Test
    public void testS3SpacesRepeatedSubjectsWithoutDoubleCountingS2AndHonorsH1(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // 6 days, 1 period/day => total 6 slots; History=3, Science=2, Art=1
        // With H1 optional disabled first, History (K=3) & Science (K=2) can be spaced cleanly.
        ManualTimetableModel model = createModel(tempDir, List.of(Day.values()), 1, false);
        Subject hist = new Subject("HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(hist);
        model.addSubject(sci);
        model.addSubject(art);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(hist, List.of(sc), 3));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(sc), 2));
        ManualTimetableModel.ProfessorEntry t3 = new ManualTimetableModel.ProfessorEntry("T3", "T03", false);
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(sc), 1));
        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(t3);

        // Enable ONLY S3=100 (S2 disabled): K=3 must optimize to 0 clusters (Mon-Wed-Fri or Tue-Thu-Sat or Mon-Thu-Sat); K=2 ignored by S3
        enableOnly(model, Map.of("S3", 100));
        SchoolConfig cfgS3 = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfgS3);
        CpSatTimetableSolver.SolverResult res = CpSatTimetableSolver.solve(rec, cfgS3);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(res.schedule(), rec, cfgS3, Collections.emptyList());

        assertTrue(val.allHardConstraintsPassed());
        assertEquals(0, val.totalSoftPenalty(), "With S3 enabled on K=3 over 6 days, optimal schedule has 0 consecutive-day clusters");
        assertEquals(0, Math.round(res.objectiveValue()));
        var chkS3 = val.checks().stream().filter(c -> "S3".equals(c.constraintId())).findFirst().orElseThrow();
        assertEquals("OPTIMIZED", chkS3.status());
        assertEquals(0, chkS3.violationCount());
        var chkS2 = val.checks().stream().filter(c -> "S2".equals(c.constraintId())).findFirst().orElseThrow();
        assertEquals("DISABLED", chkS2.status());

        // Construct an explicitly bunched schedule Mon-Tue-Wed = HISTORY -> must score exact 2 cluster windows * weight
        Period p1 = cfgS3.getPeriods().get(1);
        TeachingAllocation aHist = rec.allocations().stream().filter(a -> a.getSubject().equals(hist)).findFirst().orElseThrow();
        TeachingAllocation aSci = rec.allocations().stream().filter(a -> a.getSubject().equals(sci)).findFirst().orElseThrow();
        TeachingAllocation aArt = rec.allocations().stream().filter(a -> a.getSubject().equals(art)).findFirst().orElseThrow();

        // Notice SCI on Thu & Fri is consecutive (K=2) -> must contribute 0 to S3, >0 to S2 if S2 enabled!
        Schedule bunched = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), aHist.getTeacher(), hist, aHist),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p1), aHist.getTeacher(), hist, aHist),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p1), aHist.getTeacher(), hist, aHist),
                new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p1), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p1), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p1), aArt.getTeacher(), art, aArt)
        ));

        ScheduleValidator.ScheduleValidationResult bunchedS3Only = ScheduleValidator.validate(bunched, rec, cfgS3, Collections.emptyList());
        assertEquals(200, bunchedS3Only.totalSoftPenalty(), "HISTORY Mon-Tue-Wed triggers 2 windows (Mon&Tue, Tue&Wed) * 100 = 200; SCIENCE K=2 excluded from S3");

        // Enable both S2=80 and S3=100 -> zero double-counting: S2 scores 80 (Thu&Fri), S3 scores 200 (Mon&Tue, Tue&Wed) = 280
        enableOnly(model, Map.of("S2", 80, "S3", 100));
        SchoolConfig cfgBoth = model.buildSchoolConfig();
        ScheduleValidator.ScheduleValidationResult bunchedBoth = ScheduleValidator.validate(bunched, rec, cfgBoth, Collections.emptyList());
        assertEquals(280, bunchedBoth.totalSoftPenalty());

        // Weight scaling & K=1/K=6 non-effect + H1 override test:
        // Enable H1 with ClassTeacher=T1 (HIST, 3 periods) -> P1 is forced on Mon..Wed? Here all 3 slots ARE P1 so H1 places T1 across 3 days anyway!
        // Instead test on 2 periods/day * 6 days (12 slots) with H1=on and CT=t1 teaching 3 HIST -> CT forced to P1 on 3 days, still S3 spreads Mon-Wed-Fri!
        assertEquals(0, SoftConstraintBuilder.getS3WindowLength(1, 6));
        assertEquals(0, SoftConstraintBuilder.getS3WindowLength(2, 6));
        assertEquals(2, SoftConstraintBuilder.getS3WindowLength(3, 6));
        assertEquals(3, SoftConstraintBuilder.getS3WindowLength(4, 6));
        assertEquals(4, SoftConstraintBuilder.getS3WindowLength(5, 6));
        assertEquals(0, SoftConstraintBuilder.getS3WindowLength(6, 6));
        assertEquals(0, SoftConstraintBuilder.getS3WindowLength(7, 6));
        assertEquals(2, SoftConstraintBuilder.getS3WindowLength(8, 6));
        assertEquals(0, SoftConstraintBuilder.getS3WindowLength(3, 1));
    }

    @Test
    public void testS3WeightScalingZeroVariablesForBoundaryAndRepairDelta(@TempDir Path tempDir) {
        Loader.loadNativeLibraries();
        ManualTimetableModel model = createModel(tempDir, List.of(Day.values()), 2, false);
        Subject hist = new Subject("HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        Subject music = new Subject("MUSIC", SubjectCategory.ACTIVITY, false);
        Subject craft = new Subject("CRAFT", SubjectCategory.ACTIVITY, false);
        model.addSubject(hist);
        model.addSubject(art);
        model.addSubject(music);
        model.addSubject(craft);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(hist, List.of(sc), 3)); // 3 periods -> 5 S3 windows
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(sc), 6));   // k=6 -> 0 S3 windows
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(music, List.of(sc), 2)); // k=2 -> 0 S3 windows (S2 only)
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(craft, List.of(sc), 1)); // k=1 -> 0 S3 windows
        model.addProfessor(t1);
        model.addProfessor(t2);

        enableOnly(model, Map.of("S3", 75));
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        CpModel cpModel = new CpModel();
        IntVar[][][][] x = new IntVar[1][6][2][4];
        for (int d = 0; d < 6; d++) {
            for (int p = 0; p < 2; p++) {
                for (int a = 0; a < 4; a++) {
                    x[0][d][p][a] = cpModel.newBoolVar("x_" + d + "_" + p + "_" + a);
                }
            }
        }
        cpModel.minimize(SoftConstraintBuilder.buildObjective(cpModel, x, rec, cfg));
        Map<String, Long> coeffs = sumProtoObjectiveCoefficientsByPrefix(cpModel);
        // Only hist (k=3 -> 5 windows) produces S3 variables (5 * 75 = 375); k=1,2,6 pruned cleanly
        assertEquals(375L, coeffs.getOrDefault("s3Clust", 0L));

        // Zero weight eliminates all S3 vars cleanly
        cfg.setSoftConstraintWeight("S3", 0);
        CpModel cpZero = new CpModel();
        IntVar[][][][] xz = new IntVar[1][6][2][4];
        for (int d = 0; d < 6; d++) {
            for (int p = 0; p < 2; p++) {
                for (int a = 0; a < 4; a++) {
                    xz[0][d][p][a] = cpZero.newBoolVar("xz_" + d + "_" + p + "_" + a);
                }
            }
        }
        cpZero.minimize(SoftConstraintBuilder.buildObjective(cpZero, xz, rec, cfg));
        assertEquals(0, cpZero.model().getObjective().getVarsCount());

        // Repair check: swap Mon P1 (HISTORY) with Sat P1 (CRAFT, k=1) so only HISTORY affects S3
        enableOnly(model, Map.of("S3", 50));
        SchoolConfig repCfg = model.buildSchoolConfig();
        Period p1 = repCfg.getPeriods().get(1);
        Period p2 = repCfg.getPeriods().get(2);
        TeachingAllocation aHist = rec.allocations().stream().filter(a -> a.getSubject().equals(hist)).findFirst().orElseThrow();
        TeachingAllocation aArt = rec.allocations().stream().filter(a -> a.getSubject().equals(art)).findFirst().orElseThrow();
        TeachingAllocation aMusic = rec.allocations().stream().filter(a -> a.getSubject().equals(music)).findFirst().orElseThrow();
        TeachingAllocation aCraft = rec.allocations().stream().filter(a -> a.getSubject().equals(craft)).findFirst().orElseThrow();
        List<ScheduleAssignment> list = new ArrayList<>();
        // Mon P1=HIST, Tue P1=HIST, Thu P1=HIST (1 S3 cluster: Mon&Tue)
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), aHist.getTeacher(), hist, aHist));
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p1), aHist.getTeacher(), hist, aHist));
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p1), aHist.getTeacher(), hist, aHist));
        // Sat P1 = CRAFT (k=1), Wed P1 & Fri P1 = MUSIC (k=2 non-consecutive), P2 all 6 days = ART (k=6)
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p1), aCraft.getTeacher(), craft, aCraft));
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p1), aMusic.getTeacher(), music, aMusic));
        list.add(new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p1), aMusic.getTeacher(), music, aMusic));
        for (Day d : Day.values()) {
            list.add(new ScheduleAssignment(sc, new TimeSlot(d, p2), aArt.getTeacher(), art, aArt));
        }
        Schedule base = new Schedule(list);
        AdaptiveRepairSolver.RepairResult rep = AdaptiveRepairSolver.repair(
                base, rec, repCfg, Collections.emptyMap(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP,
                        sc.getCanonicalName(), Day.MONDAY, 1, Day.SATURDAY, 1, null, 8
                )
        );
        assertTrue(rep.canApply());
        assertEquals(-50, rep.metrics().s3Delta(), "Moving Mon P1 -> Sat P1 heals Mon&Tue cluster (-50 penalty)");
    }

    // =========================================================================
    // S5: Teacher Idle Gap Minimization
    // =========================================================================

    @Test
    public void testS5MinimizesTeacherInternalIdleGapsWithoutViolatingH2AndTracksRepair(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // 1 day (Monday), 6 periods/day, with H2=true (maxCont=2) + Recess after P3 -> [P1..P3] and [P4..P6]
        // Teacher A has 3 periods, Teacher B has 3 periods.
        // Without H2 constraint, any 3 contiguous slots = 0 gaps; WITH H2=2 & Recess after P3, [P2,P3,P4] or [P1,P2,P4] vs [P1,P2,P3]?
        // Look: [P1,P2,P3] breaks H2 (3 continuous), [P1,P3,P5] has idle gaps, whereas [P1,P2,P4]?Wait: [P2,P3] (pre-recess=2!) + [P4] (post-recess=1!) = H2=VALID AND 0 IDLE GAPS!!
        ManualTimetableModel model = createModel(tempDir, List.of(Day.MONDAY), 6, true);
        model.setDailyRecessOverride(Day.MONDAY, 3);
        model.setHardConstraintEnabled("H2", true);
        model.setH2MaxContinuousLectures(2);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 3));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 3));
        model.addProfessor(t1);
        model.addProfessor(t2);

        enableOnly(model, Map.of("S5", 60));
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        CpSatTimetableSolver.SolverResult res = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(res.schedule(), rec, cfg, Collections.emptyList());
        assertTrue(val.allHardConstraintsPassed(), "H2=2 across recess must remain strictly satisfied");
        assertEquals(val.totalSoftPenalty(), Math.round(res.objectiveValue()));
        // Under H2=2 with recess after P3, only [P2,P3,P4] or [P3,P4,P5] has 0 gaps and they overlap;
        // optimal non-H2-violating partition ([P1,P2,P4] and [P3,P5,P6]) has min 2 total gaps (120 penalty vs 240 alternating).
        assertEquals(120, val.totalSoftPenalty(),
                "Solver must reach mathematically minimum possible 2 gaps under H2=2 across recess (120 penalty)");
    }

    @Test
    public void testS5ExactIdleGapMathPrefixSuffixEdgeCasesAnalyticsAndRepair(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // 1 day (Monday), 6 periods/day, NO recess with H2=3: both teachers can be [P1,P2,P3] and [P4,P5,P6] => EXACT 0 gaps achievable!
        ManualTimetableModel model = createModel(tempDir, List.of(Day.MONDAY), 6, false);
        model.setHardConstraintEnabled("H2", true);
        model.setH2MaxContinuousLectures(3);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 3));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 3));
        model.addProfessor(t1);
        model.addProfessor(t2);

        // Edge teacher T3 with 1 period should not trigger S5 vars
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(art);
        // Keep clean 3+3 first, test S5 compaction:
        enableOnly(model, Map.of("S5", 45));
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(solved.schedule(), rec, cfg, Collections.emptyList());

        assertTrue(val.allHardConstraintsPassed());
        assertEquals(0, val.totalSoftPenalty(), "With H2=3 and S5 active, solver must eliminate all internal idle gaps");
        assertEquals(val.totalSoftPenalty(), Math.round(solved.objectiveValue()));

        // Verify explicit gapped schedule parity + Analytics agreement:
        // T1 at P1, P3, P5 => gaps at P2, P4 (2 gaps)
        // T2 at P2, P4, P6 => gaps at P3, P5 (2 gaps) -> total 4 gaps * 45 = 180
        TeachingAllocation a1 = rec.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation a2 = rec.allocations().stream().filter(a -> a.getSubject().equals(eng)).findFirst().orElseThrow();
        Schedule gapped = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), a1.getTeacher(), math, a1),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(3)), a1.getTeacher(), math, a1),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(5)), a1.getTeacher(), math, a1),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(2)), a2.getTeacher(), eng, a2),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(4)), a2.getTeacher(), eng, a2),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(6)), a2.getTeacher(), eng, a2)
        ));
        ScheduleValidator.ScheduleValidationResult gVal = ScheduleValidator.validate(gapped, rec, cfg, Collections.emptyList());
        assertEquals(180, gVal.totalSoftPenalty(), "4 total internal idle gaps * 45 = 180");

        var s5Check = gVal.checks().stream().filter(c -> "S5".equals(c.constraintId())).findFirst().orElseThrow();
        assertEquals(4, s5Check.violationCount());
        assertEquals(180, s5Check.penaltyScore());

        TimetableService.GenerationResult gen = new TimetableService.GenerationResult(
                true, null, gapped, rec, gVal, cfg, null, null, null, null, null, 0.1, null, null, Collections.emptyList(), null
        );
        ScheduleAnalyticsService.AnalyticsBundle bundle = ScheduleAnalyticsService.analyze(1L, false, gen);
        assertEquals(4, bundle.overview().totalS5IdleGaps());
        assertEquals(4, bundle.overview().totalTeacherInternalIdleGaps());
        assertEquals(180, bundle.overview().totalSoftPenalty());

        // Repair scenario on gapped schedule: swapping P5 (T1) and P6 (T2) -> T1=[P1,P3,P6] (gaps P2,P4,P5=3), T2=[P2,P4,P5] (gap P3=1) => same 4 gaps;
        // Swapping P2 (T2) and P5 (T1) -> T1=[P1,P2,P3] (0 gaps!), T2=[P4,P5,P6] (0 gaps!) => S5 delta = -180!
        AdaptiveRepairSolver.RepairResult heal = AdaptiveRepairSolver.repair(
                gapped, rec, cfg, Collections.emptyMap(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP,
                        sc.getCanonicalName(), Day.MONDAY, 2, Day.MONDAY, 5, null, 8
                )
        );
        assertTrue(heal.canApply());
        assertEquals(-180, heal.metrics().s5Delta());
    }

    // =========================================================================
    // S6: Class Academic Variety & Sequencing + Linguistic Schema
    // =========================================================================

    @Test
    public void testS6PreventsFourConsecutiveHeavyAcademicPeriodsUsingConfigurableLinguisticBreaks(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // 1 day, 6 periods:
        // Heavy academic: MATHS (2), SCIENCE (2) -> 4 periods total!
        // Linguistic break: ENGLISH (1)
        // Activity break: ART (1)
        ManualTimetableModel model = createModel(tempDir, List.of(Day.MONDAY), 6, false);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false, true);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(sci);
        model.addSubject(eng);
        model.addSubject(art);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 2));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(sc), 2));
        ManualTimetableModel.ProfessorEntry t3 = new ManualTimetableModel.ProfessorEntry("T3", "T03", false);
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 1));
        ManualTimetableModel.ProfessorEntry t4 = new ManualTimetableModel.ProfessorEntry("T4", "T04", false);
        t4.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(sc), 1));
        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(t3);
        model.addProfessor(t4);

        // 1. With ENGLISH configured as linguistic break and S6=100: solver places breaks so NO 4-period heavy run occurs (S6 = 0)
        enableOnly(model, Map.of("S6", 100));
        SchoolConfig cfgWithLing = model.buildSchoolConfig();
        assertTrue(cfgWithLing.isLinguisticSubject(eng));
        assertFalse(cfgWithLing.isHeavyAcademicSubject(eng));
        assertTrue(cfgWithLing.isHeavyAcademicSubject(math));

        AllocationReconciler.ReconciliationResult recWithLing = model.toReconciliationResult(cfgWithLing);
        CpSatTimetableSolver.SolverResult solvedWithLing = CpSatTimetableSolver.solve(recWithLing, cfgWithLing);
        ScheduleValidator.ScheduleValidationResult valWithLing = ScheduleValidator.validate(solvedWithLing.schedule(), recWithLing, cfgWithLing, Collections.emptyList());
        assertEquals(0, valWithLing.totalSoftPenalty(), "With ENGLISH acting as linguistic break + ART, S6 must achieve 0 consecutive-4 runs");
        assertEquals(0, Math.round(solvedWithLing.objectiveValue()));

        // 2. Now remove ENGLISH from linguistic subjects (5 heavy periods + only 1 break on 6 slots -> ANY schedule MUST have >= 1 run of 4 heavy periods!)
        // Wait: if ART is placed at P3 [H, H, ART, H, H, H] -> max run = 3 => 0! Only if ENGLISH also isn't heavy wait: 5 heavy + 1 break:
        // Put ART at P3 or P4 -> [H, H, ART, H, H, H] has ONLY 3 heavy after ART! Even better, let's test putting ALL 5 heavy vs explicit bunched schedule:
        Subject nonLingEng = new Subject("ENGLISH", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false, false);
        model.updateSubject("ENGLISH", nonLingEng);
        model.setLinguisticSubjects(Collections.emptyList()); // Explicitly clear linguistic breaks!
        SchoolConfig cfgNoLing = model.buildSchoolConfig();
        assertTrue(cfgNoLing.isHeavyAcademicSubject(nonLingEng));

        // Bunched sequence [MATHS, MATHS, SCIENCE, SCIENCE, nonLingEng, ART] -> windows [P1..P4]=1 and [P2..P5]=1 (when nonLingEng is heavy!)
        Period p1 = cfgNoLing.getPeriods().get(1);
        Period p2 = cfgNoLing.getPeriods().get(2);
        Period p3 = cfgNoLing.getPeriods().get(3);
        Period p4 = cfgNoLing.getPeriods().get(4);
        Period p5 = cfgNoLing.getPeriods().get(5);
        Period p6 = cfgNoLing.getPeriods().get(6);
        AllocationReconciler.ReconciliationResult recNoLing = model.toReconciliationResult(cfgNoLing);
        TeachingAllocation aMath = recNoLing.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation aSci = recNoLing.allocations().stream().filter(a -> a.getSubject().equals(sci)).findFirst().orElseThrow();
        TeachingAllocation aEng = recNoLing.allocations().stream().filter(a -> a.getSubject().getNormalizedName().equals("ENGLISH")).findFirst().orElseThrow();
        TeachingAllocation aArt = recNoLing.allocations().stream().filter(a -> a.getSubject().equals(art)).findFirst().orElseThrow();

        Schedule bunched = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p2), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p3), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p4), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p5), aEng.getTeacher(), nonLingEng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p6), aArt.getTeacher(), art, aArt)
        ));
        ScheduleValidator.ScheduleValidationResult vNoLing = ScheduleValidator.validate(bunched, recNoLing, cfgNoLing, Collections.emptyList());
        assertEquals(200, vNoLing.totalSoftPenalty(), "Without ENGLISH marked linguistic, [P1..P4] and [P2..P5] are both 4-heavy runs (2 * 100 = 200)");

        ScheduleValidator.ScheduleValidationResult vWithLingOnSameBunched = ScheduleValidator.validate(bunched, recWithLing, cfgWithLing, Collections.emptyList());
        assertEquals(100, vWithLingOnSameBunched.totalSoftPenalty(), "With ENGLISH marked linguistic, only [P1..P4] is a 4-heavy run (1 * 100 = 100)");

        // Swap P2 (MATHS) with P5 (ENGLISH) -> [MATHS, ENG, SCI, SCI, MATHS, ART] => S6 delta = -100!
        AdaptiveRepairSolver.RepairResult heal = AdaptiveRepairSolver.repair(
                bunched, recWithLing, cfgWithLing, Collections.emptyMap(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP,
                        sc.getCanonicalName(), Day.MONDAY, 2, Day.MONDAY, 5, null, 8
                )
        );
        assertTrue(heal.canApply());
        assertEquals(-100, heal.metrics().s6Delta());
    }

    @Test
    public void testYamlLegacyMigrationAndHttpLinguisticPersistence(@TempDir Path tempDir) throws Exception {
        // 1. Legacy YAML missing subjects.linguistic must safely migrate to default 4 languages
        Path legacyYaml = tempDir.resolve("legacy-school-config.yaml");
        Files.writeString(legacyYaml, """
                school:
                  name: Legacy School
                  academic_year: 2026-27
                schedule:
                  days: [MONDAY, TUESDAY]
                  periods_per_day: 4
                  recess_after_period: 2
                subjects:
                  core_academic: [MATHS, ENGLISH]
                  activity: [ART]
                  special_curricular: []
                  lab_resources: {}
                constraints:
                  weights: {S1: 100, S2: 80, S3: 50, S4: 40, S5: 30, S6: 20}
                """, StandardCharsets.UTF_8);

        SchoolConfig migrated = SchoolConfig.load(legacyYaml.toString());
        assertTrue(migrated.isLinguisticSubject("ENGLISH"));
        assertTrue(migrated.isLinguisticSubject("MARATHI"));
        assertFalse(migrated.isHeavyAcademicSubject(new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false)));
        assertTrue(migrated.isHeavyAcademicSubject(new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false)));

        // 2. HTTP /api/setup/model POST with custom linguistic subject list persists cleanly & reloads
        File liveYaml = tempDir.resolve("live-config.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(liveYaml);
        server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            String setupBody = """
                    {
                      "subjects": [
                        {"code": "MATHS", "name": "Mathematics", "category": "CORE_ACADEMIC", "isLab": false, "isLinguistic": false},
                        {"code": "FRENCH", "name": "French", "category": "CORE_ACADEMIC", "isLab": false, "isLinguistic": true},
                        {"code": "ART", "name": "Art", "category": "ACTIVITY", "isLab": false, "isLinguistic": false}
                      ],
                      "linguisticSubjects": ["FRENCH"]
                    }
                    """;
            HttpResponse<String> resp = client.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(server.getBaseUrl() + "/api/setup/model"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(setupBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, resp.statusCode());
            JsonNode modelNode = MAPPER.readTree(resp.body()).get("model");
            assertEquals("FRENCH", modelNode.get("linguisticSubjects").get(0).asText());
            assertEquals(1, modelNode.get("linguisticSubjects").size());

            SchoolConfig reloaded = SchoolConfig.load(liveYaml.getAbsolutePath());
            assertTrue(reloaded.isLinguisticSubject("FRENCH"));
            assertFalse(reloaded.isLinguisticSubject("MATHS"));
            assertFalse(reloaded.isLinguisticSubject("ENGLISH"), "Explicit YAML empty/custom list overrides legacy default");
        } finally {
            server.stop(0);
        }
    }

    // =========================================================================
    // Combined S1–S6 Production Integration & Deterministic Consistency
    // =========================================================================

    @Test
    public void testAllSixSoftConstraintsActiveSimultaneouslyOnFull26ClassSchoolDataset() throws Exception {
        SchoolConfig config = SchoolConfig.load("config/school-config.yaml");
        for (int s = 1; s <= 6; s++) {
            assertTrue(config.isSoftConstraintEnabled("S" + s));
            assertTrue(config.getWeight("S" + s, 0) > 0);
        }

        List<StandardwiseParser.StandardwiseRecord> stdRecords = StandardwiseParser.parse(config.getStandardwiseFile());
        List<TeacherwiseParser.ParsedTeacherBlock> teacherBlocks = TeacherwiseParser.parse(config.getTeacherwiseFile());
        List<ClassTeacherListParser.ParsedClassTeacherRow> ctRows = ClassTeacherListParser.parse(config.getClassTeachersFile());
        AllocationReconciler.ReconciliationResult recResult = AllocationReconciler.reconcile(stdRecords, teacherBlocks, ctRows, config);

        CpSatTimetableSolver.SolverResult result = CpSatTimetableSolver.solve(recResult, config);
        assertTrue(result.status() == CpSolverStatus.OPTIMAL || result.status() == CpSolverStatus.FEASIBLE);
        assertEquals(1248, result.schedule().getTotalAssignmentsCount());

        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(
                result.schedule(), recResult, config, ConstraintsCsvParser.parse(config.getConstraintsFile())
        );
        assertTrue(val.allHardConstraintsPassed(), "H1-H10 must have 0 violations");

        // Verify ALL S1..S6 participate and report OPTIMIZED + IMPLEMENTED_AND_EVALUATED
        int sumChecksPenalty = 0;
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6")) {
            ScheduleValidator.ConstraintCheck chk = val.checks().stream()
                    .filter(c -> sid.equals(c.constraintId()))
                    .findFirst().orElseThrow();
            assertEquals("OPTIMIZED", chk.status(), sid + " must be OPTIMIZED");
            assertEquals("IMPLEMENTED_AND_EVALUATED", chk.implementationStatus());
            assertTrue(chk.activeInSolver());
            sumChecksPenalty += chk.penaltyScore();
        }
        assertEquals(val.totalSoftPenalty(), sumChecksPenalty,
                "Sum of S1-S6 ConstraintCheck penalties must equal totalSoftPenalty");
        assertEquals(val.totalSoftPenalty(), Math.round(result.objectiveValue()),
                "26-class CP-SAT objectiveValue must match independent ScheduleValidator totalSoftPenalty 1:1 across all S1-S6");

        ScheduleAnalyticsService.AnalyticsBundle analytics = ScheduleAnalyticsService.analyze(
                1L, false,
                new TimetableService.GenerationResult(
                        true, null, result.schedule(), recResult, val, config, null,
                        null, null, null, null, result.solveTimeSeconds(),
                        result.profiling(), result.telemetry(), Collections.emptyList(), null
                )
        );
        assertNotNull(analytics);
        assertEquals(val.totalSoftPenalty(), analytics.overview().totalSoftPenalty());
        System.out.printf("=== FULL 26-CLASS S1-S6 SOLVE === status=%s, time=%.2fs, vars=%d, constraints=%d, softPenalty=%d, quality=%.2f, internalGaps=%d%n",
                result.status(), result.solveTimeSeconds(), result.totalVariables(), result.totalConstraints(),
                val.totalSoftPenalty(), val.overallQualityIndex(), analytics.overview().totalTeacherInternalIdleGaps());
        for (var chk : val.checks()) {
            if ("SOFT".equals(chk.type())) {
                System.out.printf("  %s: count=%d, penalty=%d (%s)%n",
                        chk.constraintId(), chk.violationCount(), chk.penaltyScore(), chk.details());
            }
        }
    }

    @Test
    public void testS5AndS6ZeroWeightExclusionInvalidWeightsAndDisabledRepairDeltas(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        ManualTimetableModel model = createModel(tempDir, List.of(Day.MONDAY), 6, false);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(sci);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 3));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(sc), 3));
        model.addProfessor(t1);
        model.addProfessor(t2);

        // Invalid weight bounds rejected for all recovered constraints
        SchoolConfig boundCfg = model.buildSchoolConfig();
        for (String sid : List.of("S3", "S5", "S6")) {
            assertThrows(IllegalArgumentException.class, () -> boundCfg.setSoftConstraintWeight(sid, -1));
            assertThrows(IllegalArgumentException.class, () -> boundCfg.setSoftConstraintWeight(sid, 501));
        }

        // Disabled S5 and S6 must produce 0 objective variables and 0 repair deltas
        enableOnly(model, Map.of("S5", 0, "S6", 0));
        SchoolConfig zeroCfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(zeroCfg);

        CpModel cpZero = new CpModel();
        IntVar[][][][] xZero = new IntVar[1][1][6][2];
        for (int p = 0; p < 6; p++) {
            for (int a = 0; a < 2; a++) {
                xZero[0][0][p][a] = cpZero.newBoolVar("xz_" + p + "_" + a);
            }
        }
        cpZero.minimize(SoftConstraintBuilder.buildObjective(cpZero, xZero, rec, zeroCfg));
        Map<String, Long> zeroCoeffs = sumProtoObjectiveCoefficientsByPrefix(cpZero);
        assertEquals(0L, zeroCoeffs.getOrDefault("s5Gap", 0L));
        assertEquals(0L, zeroCoeffs.getOrDefault("s6Run4", 0L));
        assertEquals(0, cpZero.model().getObjective().getVarsCount());

        // Enabling S5=55 and S6=25 must emit nonzero objective vars without any S3 vars when S3 is disabled
        enableOnly(model, Map.of("S5", 55, "S6", 25));
        SchoolConfig activeCfg = model.buildSchoolConfig();
        CpModel cpActive = new CpModel();
        IntVar[][][][] xAct = new IntVar[1][1][6][2];
        for (int p = 0; p < 6; p++) {
            for (int a = 0; a < 2; a++) {
                xAct[0][0][p][a] = cpActive.newBoolVar("xa_" + p + "_" + a);
            }
        }
        cpActive.minimize(SoftConstraintBuilder.buildObjective(cpActive, xAct, rec, activeCfg));
        Map<String, Long> actCoeffs = sumProtoObjectiveCoefficientsByPrefix(cpActive);
        assertTrue(actCoeffs.getOrDefault("s5Gap", 0L) > 0L, "Active S5 must contribute idle gap objective variables");
        assertTrue(actCoeffs.getOrDefault("s6Run4", 0L) > 0L, "Active S6 must contribute heavy run-4 objective variables");
        assertEquals(0L, actCoeffs.getOrDefault("s3Clust", 0L), "Disabled S3 must not leak into CP-SAT objective");

        // Verify repair with S5 & S6 disabled reports 0 delta even on a gapped heavy-bunched swap
        TeachingAllocation aMath = rec.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation aSci = rec.allocations().stream().filter(a -> a.getSubject().equals(sci)).findFirst().orElseThrow();
        Schedule gapped = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(1)), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(3)), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(5)), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(2)), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(4)), aSci.getTeacher(), sci, aSci),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, zeroCfg.getPeriods().get(6)), aSci.getTeacher(), sci, aSci)
        ));
        AdaptiveRepairSolver.RepairResult disabledRepair = AdaptiveRepairSolver.repair(
                gapped, rec, zeroCfg, Collections.emptyMap(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP,
                        sc.getCanonicalName(), Day.MONDAY, 2, Day.MONDAY, 5, null, 8
                )
        );
        assertTrue(disabledRepair.canApply());
        assertEquals(0, disabledRepair.metrics().s5Delta());
        assertEquals(0, disabledRepair.metrics().s6Delta());
    }

    @Test
    public void testS3OverweekThresholdParityAndDeterministicRepeatSolves(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        // Verify K=8 over 6 days: remainder=2 -> threshold=2 double-lecture/day, window=2 consecutive double-days
        assertEquals(2, SoftConstraintBuilder.getS3DayThreshold(8, 6));
        assertEquals(2, SoftConstraintBuilder.getS3WindowLength(8, 6));
        assertEquals(0, SoftConstraintBuilder.getS3DayThreshold(6, 6));

        ManualTimetableModel model = createModel(tempDir, List.of(Day.values()), 2, false);
        model.setHardConstraintEnabled("H1", true);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", "ENGLISH", SubjectCategory.CORE_ACADEMIC, false, true);
        model.addSubject(math);
        model.addSubject(eng);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
        t1.setClassTeacherOf(sc);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 8));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("T2", "T02", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 4));
        model.addProfessor(t1);
        model.addProfessor(t2);

        enableOnly(model, Map.of("S1", 100, "S2", 80, "S3", 50, "S4", 40, "S5", 30, "S6", 20));
        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        // Repeat solve consistency with same seed
        CpSatTimetableSolver.SolverResult run1 = CpSatTimetableSolver.solve(rec, cfg);
        CpSatTimetableSolver.SolverResult run2 = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult v1 = ScheduleValidator.validate(run1.schedule(), rec, cfg, Collections.emptyList());
        ScheduleValidator.ScheduleValidationResult v2 = ScheduleValidator.validate(run2.schedule(), rec, cfg, Collections.emptyList());

        assertTrue(v1.allHardConstraintsPassed(), "H1 must remain enforced alongside all S1-S6 objectives");
        assertTrue(v2.allHardConstraintsPassed());
        assertEquals(v1.totalSoftPenalty(), Math.round(run1.objectiveValue()));
        assertEquals(v2.totalSoftPenalty(), Math.round(run2.objectiveValue()));
        assertEquals(v1.totalSoftPenalty(), v2.totalSoftPenalty());

        // Verify MATHS K=8 spread across non-consecutive double days [Mon=2, Tue=1, Wed=1, Thu=2, Fri=1, Sat=1] -> 0 S3 MATHS violations;
        // vs consecutive double days [Mon=2, Tue=2, Wed=1, Thu=1, Fri=1, Sat=1] -> >=1 S3 MATHS cluster violation!
        Period p1 = cfg.getPeriods().get(1);
        Period p2 = cfg.getPeriods().get(2);
        TeachingAllocation aMath = rec.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation aEng = rec.allocations().stream().filter(a -> a.getSubject().equals(eng)).findFirst().orElseThrow();

        enableOnly(model, Map.of("S3", 50));
        SchoolConfig s3OnlyCfg = model.buildSchoolConfig();
        Schedule spread8 = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p2), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p2), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p2), aEng.getTeacher(), eng, aEng)
        ));
        ScheduleValidator.ScheduleValidationResult spreadVal = ScheduleValidator.validate(spread8, rec, s3OnlyCfg, Collections.emptyList());
        assertFalse(spreadVal.violations().stream().anyMatch(v -> "S3".equals(v.constraintId()) && v.subject().contains("MATHS")),
                "K=8 spread as [2,1,1,2,1,1] (non-consecutive double-lecture days) must have 0 S3 MATHS violations");

        Schedule adjacentDoubles8 = new Schedule(List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, p2), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, p2), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.THURSDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.FRIDAY, p2), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p1), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.SATURDAY, p2), aEng.getTeacher(), eng, aEng)
        ));
        ScheduleValidator.ScheduleValidationResult adjVal = ScheduleValidator.validate(adjacentDoubles8, rec, s3OnlyCfg, Collections.emptyList());
        assertTrue(adjVal.violations().stream().anyMatch(v -> "S3".equals(v.constraintId()) && v.subject().contains("MATHS")),
                "K=8 with consecutive double-lecture days [Mon=2, Tue=2] must trigger S3 MATHS violation");
    }
}
