package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.Loader;
import com.google.ortools.sat.CpModel;
import com.google.ortools.sat.IntVar;
import com.google.ortools.sat.LinearExpr;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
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
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end test suite verifying Phase 4 Soft-Constraint System Correctness (S1–S6):
 * 1. Priority-to-weight translation into CP-SAT objective coefficients.
 * 2. Enabling and disabling supported objectives (S1, S2, S4).
 * 3. Exact objective contribution & 1:1 attribution calculations.
 * 4. Independent post-solve penalty verification.
 * 5. Simultaneous multi-objective optimization linearity.
 * 6. Deterministic conflicting soft preferences trade-off verification.
 * 7. YAML persistence & fresh config reload verification.
 * 8. Frontend/Backend HTTP API synchronization & input validation.
 * 9. Inactive objective exclusion across solver, validator, analytics, and repair previews.
 * 10. Unevaluated (S3, S5, S6) objective exclusion regardless of configured weights.
 * 11. Integer scaling bounds (1..500) without rounding or overflow artifacts.
 * 12. S1/S2/S4 regression verification.
 */
public class SoftConstraintSystemTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ManualTimetableModel createCustomDaysModel(Path tempDir, List<Day> days, int periodsPerDay) {
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig buildSchoolConfig() {
                SchoolConfig cfg = super.buildSchoolConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(15);
                return cfg;
            }
        };
        model.setDays(days);
        for (Day d : Day.values()) {
            model.setDailyPeriod(d, days.contains(d) ? periodsPerDay : 0);
            model.setDailyRecessEnabled(d, false);
        }
        model.setWeeklyRequiredPeriodsPerClass(days.size() * periodsPerDay);
        model.setStandardRange(5, 5);
        model.setDivisionCount(5, 1);
        for (int h = 1; h <= 11; h++) {
            String hid = "H" + h;
            if (!SchoolConfig.isHardConstraintMandatory(hid)) {
                model.setHardConstraintEnabled(hid, false);
            }
        }
        for (int s = 7; s <= 9; s++) {
            model.setSoftConstraintEnabled("S" + s, false);
        }
        return model;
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

    @Test
    public void testPriorityToWeightTranslationAndDisablementInCpSatObjective(@TempDir Path tempDir) {
        Loader.loadNativeLibraries();
        ManualTimetableModel model = createCustomDaysModel(tempDir, List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY), 2);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);
        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 2));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 4));
        model.addProfessor(t1);

        // Configure custom priorities: S1=250, S2=150, S4=95; S3/S5/S6 set high to prove complete exclusion
        model.setSoftConstraintWeight("S1", 250);
        model.setSoftConstraintWeight("S2", 150);
        model.setSoftConstraintWeight("S4", 95);
        model.setSoftConstraintWeight("S3", 500);
        model.setSoftConstraintWeight("S5", 500);
        model.setSoftConstraintWeight("S6", 500);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        CpModel cpModel = new CpModel();
        int numDays = cfg.getDays().size();
        List<TeachingAllocation> allocs = rec.allocations();
        IntVar[][][][] x = new IntVar[1][numDays][2][allocs.size()];
        for (int d = 0; d < numDays; d++) {
            for (int p = 0; p < 2; p++) {
                for (int a = 0; a < allocs.size(); a++) {
                    x[0][d][p][a] = cpModel.newBoolVar("x_" + d + "_" + p + "_" + a);
                }
            }
        }
        LinearExpr objActive = SoftConstraintBuilder.buildObjective(cpModel, x, rec, cfg);
        cpModel.minimize(objActive);

        Map<String, Long> coeffs = sumProtoObjectiveCoefficientsByPrefix(cpModel);
        assertEquals(250L * 2 * 3, coeffs.getOrDefault("excess", 0L), "S1 coefficient sum must equal wS1 * allocs * days");
        assertEquals(150L * 2, coeffs.getOrDefault("adj", 0L), "S2 coefficient sum must equal wS2 * adjacent pairs");
        assertEquals(95L * 3, coeffs.getOrDefault("dev", 0L), "S4 coefficient sum must equal wS4 * teacher days");
        assertEquals(3, coeffs.size(), "On 3-day/2-period grid only S1 (excess), S2 (adj), and S4 (dev) terms apply");

        // Now disable S1..S9 -> zero objective terms built!
        cfg.setSoftConstraintEnabled("S1", false);
        cfg.setSoftConstraintWeight("S2", 0);
        cfg.setSoftConstraintEnabled("S3", false);
        cfg.setSoftConstraintEnabled("S4", false);
        cfg.setSoftConstraintEnabled("S5", false);
        cfg.setSoftConstraintEnabled("S6", false);
        cfg.setSoftConstraintEnabled("S7", false);
        cfg.setSoftConstraintEnabled("S8", false);
        cfg.setSoftConstraintEnabled("S9", false);
        CpModel disabledModel = new CpModel();
        IntVar[][][][] xd = new IntVar[1][numDays][2][allocs.size()];
        for (int d = 0; d < numDays; d++) {
            for (int p = 0; p < 2; p++) {
                for (int a = 0; a < allocs.size(); a++) {
                    xd[0][d][p][a] = disabledModel.newBoolVar("xd_" + d + "_" + p + "_" + a);
                }
            }
        }
        LinearExpr objDisabled = SoftConstraintBuilder.buildObjective(disabledModel, xd, rec, cfg);
        disabledModel.minimize(objDisabled);
        assertEquals(0, disabledModel.model().getObjective().getVarsCount(),
                "Disabling all S1-S6 objectives must produce empty objective");
    }

    @Test
    public void testDeterministicConflictingObjectivesS1VsS2RespondsToPriorityFlip(@TempDir Path tempDir) throws Exception {
        // Construct a tight 2-day timetable (Monday, Tuesday; 2 periods/day) with:
        // - 2-period Subject A (MATHS):
        //   Option 1: both periods on same day -> incurs S1=1*wS1 (since k=2<=2 days, targetMax=1), S2=0!
        //   Option 2: 1 period Monday, 1 period Tuesday -> incurs S1=0, S2=1*wS2 (consecutive days Mon&Tue)!
        // - 2-period Subject B (ENGLISH): mirrors same structure (or forced complementary).
        // Flipping S1 vs S2 weights deterministically switches the optimal assignment between clustered vs consecutive-day!
        ManualTimetableModel model = createCustomDaysModel(tempDir, List.of(Day.MONDAY, Day.TUESDAY), 2);
        // Case B intentionally clusters a 2-period/week subject onto 1 day to test S1 vs S2 soft trade-offs
        model.setHardConstraintEnabled("H12", false);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);
        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 2));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 2));
        model.addProfessor(t1);
        model.setSoftConstraintEnabled("S4", false);

        // Case A: S1 dominates S2 (wS1=300, wS2=20) -> Solver avoids same-day double clustering, picks consecutive days (S1=0, S2=2*20=40)
        model.setSoftConstraintWeight("S1", 300);
        model.setSoftConstraintWeight("S2", 20);
        SchoolConfig cfgA = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult recA = model.toReconciliationResult(cfgA);
        CpSatTimetableSolver.SolverResult resA = CpSatTimetableSolver.solve(recA, cfgA);
        ScheduleValidator.ScheduleValidationResult valA = ScheduleValidator.validate(resA.schedule(), recA, cfgA, Collections.emptyList());

        assertEquals(40, valA.totalSoftPenalty());
        assertEquals(40, Math.round(resA.objectiveValue()));
        assertEquals(0, valA.checks().stream().filter(c -> "S1".equals(c.constraintId())).findFirst().orElseThrow().penaltyScore());
        assertEquals(40, valA.checks().stream().filter(c -> "S2".equals(c.constraintId())).findFirst().orElseThrow().penaltyScore());

        // Case B: S2 dominates S1 (wS1=20, wS2=300) -> Solver avoids consecutive days, picks same-day blocks (S1=2*20=40, S2=0)
        model.setSoftConstraintWeight("S1", 20);
        model.setSoftConstraintWeight("S2", 300);
        SchoolConfig cfgB = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult recB = model.toReconciliationResult(cfgB);
        CpSatTimetableSolver.SolverResult resB = CpSatTimetableSolver.solve(recB, cfgB);
        ScheduleValidator.ScheduleValidationResult valB = ScheduleValidator.validate(resB.schedule(), recB, cfgB, Collections.emptyList());

        assertEquals(40, valB.totalSoftPenalty());
        assertEquals(40, Math.round(resB.objectiveValue()));
        assertEquals(40, valB.checks().stream().filter(c -> "S1".equals(c.constraintId())).findFirst().orElseThrow().penaltyScore());
        assertEquals(0, valB.checks().stream().filter(c -> "S2".equals(c.constraintId())).findFirst().orElseThrow().penaltyScore());
    }

    @Test
    public void testInactiveAndUnevaluatedExclusion(@TempDir Path tempDir) {
        // 3 days (Mon, Tue, Wed), 2 periods/day, Teacher teaches 6 periods total -> avgDaily = 2
        // Construct schedule with heavy imbalance & clustered day:
        // Mon P1,P2: MATHS (excess 1, hasDay) ; Tue P1,P2: MATHS? Wait: let's do 4 periods on 3 days with S1, S2, S4 measurable!
        ManualTimetableModel model = createCustomDaysModel(tempDir, List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY), 2);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);
        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Teacher Two", "T02", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 2));
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 4));
        model.addProfessor(t1);
        model.addProfessor(t2);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        TeachingAllocation aMath = rec.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation aEng = rec.allocations().stream().filter(a -> a.getSubject().equals(eng)).findFirst().orElseThrow();

        // Schedule: Mon=[MATH, MATH], Tue=[ENG, ENG], Wed=[ENG, ENG]
        // Expected on all-active default weights (S1=100, S2=80, S4=40):
        // S1: MATHS Mon excess=1 (1*100=100); ENG k=4 > 3 days => targetMax=2, Tue=2 (0), Wed=2 (0) => S1=100
        // S2: MATHS Mon only => adj=0 => S2=0
        // S4: t1 total=2 <= 3 days (skip); t2 total=4 > 3 days, avg=Math.round(4/3f)=1 -> Mon=0(|0-1|=1), Tue=2(|2-1|=1), Wed=2(|2-1|=1) -> 3 devs * 40 = 120
        List<ScheduleAssignment> assigns = List.of(
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(2)), aMath.getTeacher(), math, aMath),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, cfg.getPeriods().get(1)), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.TUESDAY, cfg.getPeriods().get(2)), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, cfg.getPeriods().get(1)), aEng.getTeacher(), eng, aEng),
                new ScheduleAssignment(sc, new TimeSlot(Day.WEDNESDAY, cfg.getPeriods().get(2)), aEng.getTeacher(), eng, aEng)
        );
        Schedule schedule = new Schedule(assigns);

        ScheduleValidator.ScheduleValidationResult allOn = ScheduleValidator.validate(schedule, rec, cfg, Collections.emptyList());
        assertEquals(220, allOn.totalSoftPenalty());

        // Disable S4 and S3 -> both must report DISABLED (0 penalty), while active S5 & S6 report OPTIMIZED
        cfg.setSoftConstraintEnabled("S4", false);
        cfg.setSoftConstraintEnabled("S3", false);
        cfg.setSoftConstraintWeight("S3", 0);
        cfg.setSoftConstraintWeight("S5", 500);
        ScheduleValidator.ScheduleValidationResult s4Off = ScheduleValidator.validate(schedule, rec, cfg, Collections.emptyList());
        assertEquals(100, s4Off.totalSoftPenalty());

        ScheduleValidator.ConstraintCheck cS4 = s4Off.checks().stream().filter(c -> "S4".equals(c.constraintId())).findFirst().orElseThrow();
        assertEquals("DISABLED", cS4.status());
        assertEquals("DISABLED", cS4.implementationStatus());
        assertFalse(cS4.activeInSolver());
        assertEquals(0, cS4.penaltyScore());

        ScheduleValidator.ConstraintCheck cS3 = s4Off.checks().stream().filter(c -> "S3".equals(c.constraintId())).findFirst().orElseThrow();
        assertEquals("DISABLED", cS3.status());
        assertEquals("DISABLED", cS3.implementationStatus());
        assertFalse(cS3.activeInSolver());
        assertEquals(0, cS3.penaltyScore());

        for (String activeRem : List.of("S5", "S6")) {
            ScheduleValidator.ConstraintCheck uc = s4Off.checks().stream().filter(c -> activeRem.equals(c.constraintId())).findFirst().orElseThrow();
            assertEquals("OPTIMIZED", uc.status(), activeRem + " must report OPTIMIZED when active");
            assertEquals("IMPLEMENTED_AND_EVALUATED", uc.implementationStatus());
            assertTrue(uc.activeInSolver());
            assertEquals(0, uc.penaltyScore());
        }

        // Analytics bundle agrees 1:1
        TimetableService.GenerationResult gen = new TimetableService.GenerationResult(
                true, null, schedule, rec, s4Off, cfg, null, null, null, null, null, 0.1, null, null, Collections.emptyList(), null
        );
        ScheduleAnalyticsService.AnalyticsBundle bundle = ScheduleAnalyticsService.analyze(1L, false, gen);
        assertEquals(100, bundle.overview().totalSoftPenalty());
        var bS4 = bundle.overview().objectiveBreakdown().stream().filter(o -> "S4".equals(o.id())).findFirst().orElseThrow();
        assertEquals("DISABLED", bS4.status());
        assertEquals(0, bS4.penaltyScore());
    }

    @Test
    public void testHttpConstraintsSyncYamlPersistenceWorkspaceSolveAndIntegerBounds(@TempDir Path tempDir) throws Exception {
        File yamlFile = tempDir.resolve("school-config.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(yamlFile);
        try {
            // Configure lightweight 1-class preset before HTTP mutations
            ManualTimetableModel activeModel = server.getActiveModel();
            activeModel.setDays(List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY));
            for (Day d : Day.values()) {
                activeModel.setDailyPeriod(d, activeModel.getDays().contains(d) ? 2 : 0);
                activeModel.setDailyRecessEnabled(d, false);
            }
            activeModel.setWeeklyRequiredPeriodsPerClass(6);
            activeModel.setStandardRange(5, 5);
            activeModel.setDivisionCount(5, 1);

            server.start();
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String baseUrl = server.getBaseUrl();

            // 1. Invalid negative / >500 weights rejected with 400 Bad Request
            HttpResponse<String> badResp = client.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(baseUrl + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"softConstraints\":{\"S1\":{\"enabled\":true,\"weight\":750}}}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(400, badResp.statusCode());

            HttpResponse<String> badCompatResp = client.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(baseUrl + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"weights\":{\"S2\":-10}}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(400, badCompatResp.statusCode());

            // 2. Valid update across all S1..S6: S1,S3,S4,S5 enabled; S2 & S6 disabled
            String updatePayload = """
                    {
                      "softConstraints": {
                        "S1": {"enabled": true, "weight": 500},
                        "S2": {"enabled": false, "weight": 110},
                        "S3": {"enabled": true, "weight": 300},
                        "S4": {"enabled": true, "weight": 1},
                        "S5": {"enabled": true, "weight": 200},
                        "S6": {"enabled": false, "weight": 100}
                      }
                    }
                    """;
            HttpResponse<String> postResp = client.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(baseUrl + "/api/constraints"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(updatePayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, postResp.statusCode());
            JsonNode softDto = MAPPER.readTree(postResp.body()).get("constraints").get("softConstraints");

            assertEquals(500, softDto.get("S1").get("weight").asInt());
            assertTrue(softDto.get("S1").get("activeInSolver").asBoolean());
            assertEquals("IMPLEMENTED_AND_EVALUATED", softDto.get("S1").get("implementationStatus").asText());

            assertFalse(softDto.get("S2").get("activeInSolver").asBoolean());
            assertFalse(softDto.get("S2").get("enabled").asBoolean());
            assertEquals("DISABLED", softDto.get("S2").get("implementationStatus").asText());

            assertEquals(300, softDto.get("S3").get("weight").asInt());
            assertTrue(softDto.get("S3").get("enabled").asBoolean());
            assertTrue(softDto.get("S3").get("activeInSolver").asBoolean());
            assertEquals("IMPLEMENTED_AND_EVALUATED", softDto.get("S3").get("implementationStatus").asText());

            assertEquals(1, softDto.get("S4").get("weight").asInt());
            assertTrue(softDto.get("S4").get("activeInSolver").asBoolean());

            assertEquals(200, softDto.get("S5").get("weight").asInt());
            assertTrue(softDto.get("S5").get("enabled").asBoolean());
            assertTrue(softDto.get("S5").get("activeInSolver").asBoolean());
            assertEquals("IMPLEMENTED_AND_EVALUATED", softDto.get("S5").get("implementationStatus").asText());

            assertFalse(softDto.get("S6").get("enabled").asBoolean());
            assertFalse(softDto.get("S6").get("activeInSolver").asBoolean());
            assertEquals("DISABLED", softDto.get("S6").get("implementationStatus").asText());

            // 3. Reload persisted YAML directly via SchoolConfig.load and verify exact persistence
            assertTrue(yamlFile.exists());
            SchoolConfig reloaded = SchoolConfig.load(yamlFile.getAbsolutePath());
            assertEquals(500, reloaded.getWeight("S1", 0));
            assertTrue(reloaded.isSoftConstraintEnabled("S1"));
            assertFalse(reloaded.isSoftConstraintEnabled("S2"));
            assertTrue(reloaded.isSoftConstraintEnabled("S3"));
            assertEquals(300, reloaded.getWeight("S3", 0));
            assertEquals(1, reloaded.getWeight("S4", 0));
            assertTrue(reloaded.isSoftConstraintEnabled("S5"));
            assertEquals(200, reloaded.getWeight("S5", 0));
            assertFalse(reloaded.isSoftConstraintEnabled("S6"));

            // 4. Verify EditPreview & AdaptiveRepairSolver respect active S1,S3,S4,S5 vs DISABLED S2,S6
            Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
            activeModel.clearSubjects();
            activeModel.addSubject(math);
            activeModel.clearProfessors();
            SchoolClass sc = activeModel.getGeneratedClasses().get(0);
            ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("T1", "T01", false);
            t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 6));
            activeModel.addProfessor(t1);
            for (int h = 1; h <= 11; h++) {
                if (!SchoolConfig.isHardConstraintMandatory("H" + h)) activeModel.setHardConstraintEnabled("H" + h, false);
            }
            reloaded.setHardConstraintEnabled("H11", false);

            AllocationReconciler.ReconciliationResult rec = activeModel.toReconciliationResult(reloaded);
            CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(rec, reloaded);
            ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(solved.schedule(), rec, reloaded, Collections.emptyList());
            ScheduleEditorService editor = server.getEditorService();
            editor.setLatestResult(new TimetableService.GenerationResult(
                    true, null, solved.schedule(), rec, val, reloaded,
                    tempDir.toFile(), null, null, null, null, 0.1, null, null, Collections.emptyList(), null
            ));
            var editOutcome = editor.validateSwapEdit("5-A", "MONDAY", 1, "TUESDAY", 1);
            assertNotNull(editOutcome.preview());
            var s2Impact = editOutcome.preview().softObjectiveImpacts().stream()
                    .filter(i -> "S2".equals(i.constraintId())).findFirst().orElseThrow();
            var s3Impact = editOutcome.preview().softObjectiveImpacts().stream()
                    .filter(i -> "S3".equals(i.constraintId())).findFirst().orElseThrow();
            var s6Impact = editOutcome.preview().softObjectiveImpacts().stream()
                    .filter(i -> "S6".equals(i.constraintId())).findFirst().orElseThrow();
            assertEquals("DISABLED", s2Impact.status());
            assertFalse(s2Impact.evaluated());
            assertEquals("OPTIMIZED", s3Impact.status());
            assertTrue(s3Impact.evaluated());
            assertEquals("DISABLED", s6Impact.status());
            assertFalse(s6Impact.evaluated());

            ScheduleEditorService.RepairPreviewOutcome repairPreview = editor.previewRepair(
                    "5-A", "REPAIR_CONFLICTS", null, null, null, null, null, 15
            );
            var repairS2 = repairPreview.repair().metrics().softObjectiveImpacts().stream()
                    .filter(i -> "S2".equals(i.constraintId())).findFirst().orElseThrow();
            var repairS3 = repairPreview.repair().metrics().softObjectiveImpacts().stream()
                    .filter(i -> "S3".equals(i.constraintId())).findFirst().orElseThrow();
            assertEquals("DISABLED", repairS2.statusAfter());
            assertFalse(repairS2.evaluated());
            assertEquals("OPTIMIZED", repairS3.statusAfter());
            assertTrue(repairS3.evaluated());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testS1SinglePeriodVariablePruningPreservesExactParity(@TempDir Path tempDir) throws Exception {
        Loader.loadNativeLibraries();
        ManualTimetableModel model = createCustomDaysModel(tempDir, List.of(Day.MONDAY, Day.TUESDAY), 2);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(eng);
        model.addSubject(art);

        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 2)); // k=2 > targetMax=1 -> excess tracked
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(sc), 1));  // k=1 <= targetMax=1 -> pruned
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(sc), 1));  // k=1 <= targetMax=1 -> pruned
        model.addProfessor(t1);
        model.setSoftConstraintWeight("S1", 200);
        model.setSoftConstraintWeight("S2", 80);
        model.setSoftConstraintWeight("S4", 40);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        CpModel cpModel = new CpModel();
        int numDays = cfg.getDays().size();
        List<TeachingAllocation> allocs = rec.allocations();
        IntVar[][][][] x = new IntVar[1][numDays][2][allocs.size()];
        for (int d = 0; d < numDays; d++) {
            for (int p = 0; p < 2; p++) {
                for (int a = 0; a < allocs.size(); a++) {
                    x[0][d][p][a] = cpModel.newBoolVar("x_" + d + "_" + p + "_" + a);
                }
            }
        }
        cpModel.minimize(SoftConstraintBuilder.buildObjective(cpModel, x, rec, cfg));

        long excessVarCount = cpModel.model().getVariablesList().stream()
                .filter(v -> v.getName().startsWith("excess_"))
                .count();
        assertEquals(2L, excessVarCount, "Only k=2 allocation (2 days) should build excess variables; k=1 allocations pruned");

        CpSatTimetableSolver.SolverResult solved = CpSatTimetableSolver.solve(rec, cfg);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(solved.schedule(), rec, cfg, Collections.emptyList());
        assertEquals(val.totalSoftPenalty(), Math.round(solved.objectiveValue()),
                "Pruned S1 model must preserve exact 1:1 CP-SAT to ScheduleValidator parity");
    }
}
