package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.sat.CpSolverStatus;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.SolverDiagnosticsService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.1 regression tests verifying:
 * - Authentic OR-Tools telemetry capture (status, wall time, variables, constraints, conflicts, branches, bounds)
 * - Failure classification distinction (OPTIMAL/FEASIBLE/INFEASIBLE/TIMEOUT/UNKNOWN/MODEL_INVALID/INVALID_INPUT/CANCELLED)
 * - Structured InputValidator checks (H1 contention, H1+H6 PE CT conflict, H2 pigeonhole ceiling, H6/H7/H8/H10 budgets)
 * - Pure CP-SAT INFEASIBLE UNSAT assumption core extraction via SolverDiagnosticsService
 * - Cancellation and failure preservation over HTTP (/api/solve/start, /cancel, /status, /diagnostics, /schedule/summary, /health)
 */
public class SolverDiagnosticsServiceTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    private ManualTimetableModel createIsolatedModel(Path tempDir, int standardsStart, int standardsEnd, int divisionsPerStd, int periodsPerDay) {
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig getStructureConfig() {
                SchoolConfig cfg = super.getStructureConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(15);
                return cfg;
            }
        };
        model.setStandardsRange(standardsStart, standardsEnd);
        for (int s = standardsStart; s <= standardsEnd; s++) {
            model.setDivisionCount(s, divisionsPerStd);
        }
        int weeklyTotal = 0;
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, periodsPerDay);
            weeklyTotal += periodsPerDay;
            model.setDailyRecessEnabled(d, periodsPerDay >= 4);
            model.setDailyRecessOverride(d, Math.max(1, periodsPerDay / 2));
        }
        model.setWeeklyRequiredPeriodsPerClass(weeklyTotal);
        return model;
    }

    @Test
    public void testValidSolveCapturesTelemetryAndDiagnostics(@TempDir Path tempDir) {
        ManualTimetableModel model = createIsolatedModel(tempDir, 5, 5, 2, 4);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(eng);
        model.addSubject(sci);
        model.addSubject(art);

        List<SchoolClass> classes = model.getGeneratedClasses();
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Prof A", "TA", false);
        t1.setClassTeacherOf(classes.get(0));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, classes, 8));

        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Prof B", "TB", false);
        t2.setClassTeacherOf(classes.get(1));
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, classes, 8));

        ManualTimetableModel.ProfessorEntry t3 = new ManualTimetableModel.ProfessorEntry("Prof C", "TC", false);
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(sci, classes, 4));
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(art, classes, 4));

        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(t3);

        TimetableService.GenerationResult result = TimetableService.generate(model, null);
        assertTrue(result.isSuccess(), "Valid 2-class model should solve cleanly: " + result.errorMessage());
        assertNotNull(result.telemetry(), "SolverTelemetry must be populated");
        assertTrue(Set.of("OPTIMAL", "FEASIBLE").contains(result.telemetry().outcomeClassification()),
                "Outcome must be OPTIMAL or FEASIBLE, got: " + result.telemetry().outcomeClassification());
        assertTrue(result.telemetry().phase1Variables() > 0);
        assertTrue(result.telemetry().phase1Constraints() > 0);
        assertTrue(result.telemetry().phase2Variables() > 0);
        assertTrue(result.telemetry().phase2Constraints() > 0);
        assertTrue(result.telemetry().totalDurationSeconds() >= 0.0);
        assertNotNull(result.telemetry().objectiveValue());
        assertNotNull(result.telemetry().bestObjectiveBound());

        SolverDiagnosticsService.SolverDiagnosticsReport diag = result.diagnosticsReport();
        assertNotNull(diag);
        assertEquals("COMPLETED", diag.jobStatus());
        assertEquals(result.telemetry().outcomeClassification(), diag.outcomeClassification());
        assertTrue(diag.diagnostics().stream().noneMatch(d -> "ERROR".equals(d.severity())));
    }

    @Test
    public void testInputValidatorDetectsStructuralFailuresAndFixesMissingCtPlaceholder(@TempDir Path tempDir) {
        // 1. Missing Class Teacher should NOT emit "SEEMA L", and H1 multi-class contention + H2 ceiling + zero slots
        ManualTimetableModel model = createIsolatedModel(tempDir, 5, 5, 2, 4);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject pe = new Subject("PHYSICAL EDUCATION", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(pe);

        List<SchoolClass> classes = model.getGeneratedClasses();
        // Teacher assigned as CT for 5-A via pe only, while H1 and H6(P1) conflict
        ManualTimetableModel.ProfessorEntry tPe = new ManualTimetableModel.ProfessorEntry("Coach P", "TP", false);
        tPe.setClassTeacherOf(classes.get(0));
        tPe.addAllocation(new ManualTimetableModel.AllocationEntry(pe, List.of(classes.get(0)), 6));

        // Second class 5-B has NO CT assigned at all
        ManualTimetableModel.ProfessorEntry tMath = new ManualTimetableModel.ProfessorEntry("Prof Math", "TM", false);
        tMath.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(0)), 18));
        tMath.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(1)), 24)); // 42 periods exceeds 6*4=24!

        model.addProfessor(tPe);
        model.addProfessor(tMath);

        TimetableService.GenerationResult result = TimetableService.generate(model, null);
        assertFalse(result.isSuccess());
        assertNotNull(result.diagnosticsReport());
        assertEquals("INVALID_INPUT", result.diagnosticsReport().outcomeClassification());
        assertEquals("FAILED", result.diagnosticsReport().jobStatus());
        assertFalse(result.diagnosticsReport().diagnostics().isEmpty());

        SchoolConfig cfg = model.getStructureConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        List<InputValidator.ValidationCheckResult> checks = InputValidator.validate(rec, cfg);
        assertNotNull(checks);
        assertTrue(checks.stream().anyMatch(c ->
                "DATA_QUALITY_ISSUE".equals(c.category())
                        && c.targetEntity().equals("Unassigned (" + classes.get(1).getDisplayName() + ")")
                        && !c.targetEntity().contains("SEEMA L")),
                "Missing CT diagnostic must report Unassigned(class) instead of hardcoded SEEMA L");
        assertTrue(checks.stream().anyMatch(c -> "H1_H6_Period1_Conflict".equals(c.category()) && "FAIL".equals(c.status())),
                "Must detect H1+H6 PE-only class teacher conflict");
        assertTrue(checks.stream().anyMatch(c -> "Teacher_Workload_Capacity".equals(c.category()) && "FAIL".equals(c.status())),
                "Must detect teacher weekly workload overflow");

        SolverDiagnosticsService.SolverDiagnosticsReport inputDiag =
                SolverDiagnosticsService.buildFromInputValidation(checks, rec, cfg, 0.05);
        assertEquals("INVALID_INPUT", inputDiag.outcomeClassification());
        assertFalse(inputDiag.diagnostics().isEmpty());
        assertTrue(inputDiag.diagnostics().stream()
                .allMatch(d -> d.explanation() != null && !d.explanation().isBlank() && d.suggestedAction() != null));
    }

    @Test
    public void testInputValidatorDetectsH1ContentionH2PigeonholeH8AndH10Budgets() {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 2);
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, 8);
            model.setDailyRecessEnabled(d, true);
            model.setDailyRecessOverride(d, 4);
        }
        model.setWeeklyRequiredPeriodsPerClass(48);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject comp = new Subject("COMP", SubjectCategory.LAB, true);
        Subject pe = new Subject("PHYSICAL EDUCATION", SubjectCategory.ACTIVITY, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(comp);
        model.addSubject(pe);
        model.addSubject(art);

        List<SchoolClass> classes = model.getGeneratedClasses();
        // Note: assign same teacher to teach ClassTeacher_A and manually create 2 ClassTeacherMappings for contention test
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T1", false);
        t1.setClassTeacherOf(classes.get(0));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(0)), 44)); // > computeWeeklyMaxUnderH2 = 36!
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(1)), 4));

        ManualTimetableModel.ProfessorEntry tAct = new ManualTimetableModel.ProfessorEntry("Teacher Act", "TA", false);
        tAct.setClassTeacherOf(classes.get(1));
        tAct.addAllocation(new ManualTimetableModel.AllocationEntry(pe, List.of(classes.get(0)), 2));
        tAct.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(classes.get(0)), 14)); // PE+ART=16 > 12 (H8 cap=2/day*6)
        tAct.addAllocation(new ManualTimetableModel.AllocationEntry(pe, List.of(classes.get(1)), 8));
        tAct.addAllocation(new ManualTimetableModel.AllocationEntry(comp, List.of(classes.get(1)), 6)); // PE+COMP=14 > 12 halves (H10)

        model.addProfessor(t1);
        model.addProfessor(tAct);

        SchoolConfig cfg = model.buildSchoolConfig();
        AllocationReconciler.ReconciliationResult baseRec = model.toReconciliationResult(cfg);

        // Inject dual CT assignment into a synthetic ReconciliationResult to exercise H1 multi-class CT contention check
        Map<SchoolClass, ClassTeacherMapping> dualCtMap = new LinkedHashMap<>(baseRec.classTeacherMappings());
        Teacher teacherT1 = baseRec.teachers().stream().filter(t -> t.getCode().equals("T1")).findFirst().orElseThrow();
        dualCtMap.put(classes.get(1), new ClassTeacherMapping(classes.get(1), teacherT1, null));
        AllocationReconciler.ReconciliationResult recWithDualCt = new AllocationReconciler.ReconciliationResult(
                baseRec.classes(), baseRec.classMap(),
                baseRec.teachers(), baseRec.teacherMap(),
                baseRec.subjects(), baseRec.subjectMap(),
                baseRec.allocations(), dualCtMap, baseRec.report()
        );

        List<InputValidator.ValidationCheckResult> checks = InputValidator.validate(recWithDualCt, cfg);
        assertTrue(checks.stream().anyMatch(c -> "H1_Class_Teacher_Contention".equals(c.category()) && "FAIL".equals(c.status())));
        assertTrue(checks.stream().anyMatch(c -> "H2_Continuous_Lecture_Capacity".equals(c.category()) && "FAIL".equals(c.status())));
        assertTrue(checks.stream().anyMatch(c -> "H8_Daily_Activity_Capacity".equals(c.category()) && "FAIL".equals(c.status())));
        assertTrue(checks.stream().anyMatch(c -> "H10_PE_Computer_Partition_Capacity".equals(c.category()) && "FAIL".equals(c.status())));
    }

    @Test
    public void testPureCpSatInfeasibilityExtractsAssumptionCoreDiagnostics(@TempDir Path tempDir) {
        // Construct a subtle 2-day, 2-period/day schedule (total 4 slots per class) that passes ALL InputValidator checks
        // yet is strictly INFEASIBLE in OR-Tools Phase 1 due to H1 (forces T1/T2 into Period 1) + H4 (shared T_SH clashes on Period 2).
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig getStructureConfig() {
                SchoolConfig cfg = super.getStructureConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(15);
                cfg.setDays(List.of(Day.MONDAY, Day.TUESDAY));
                return cfg;
            }
        };
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 2);
        model.setPeriodsPerDay(2);
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, 2);
            model.setDailyRecessEnabled(d, false);
        }
        model.setWeeklyRequiredPeriodsPerClass(4);
        model.setRecessAfterPeriod(1);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(sci);

        List<SchoolClass> classes = model.getGeneratedClasses();
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Prof CT1", "TCT1", false);
        t1.setClassTeacherOf(classes.get(0));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(0)), 2));

        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Prof CT2", "TCT2", false);
        t2.setClassTeacherOf(classes.get(1));
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classes.get(1)), 2));

        ManualTimetableModel.ProfessorEntry tShared = new ManualTimetableModel.ProfessorEntry("Prof Shared", "TSH", false);
        tShared.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(classes.get(0)), 2));
        tShared.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(classes.get(1)), 2));

        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(tShared);

        TimetableService.GenerationResult result = TimetableService.generate(model, null);
        assertFalse(result.isSuccess(), "Subtle H1+H4 contention must fail in CP-SAT");
        assertNotNull(result.diagnosticsReport());
        assertEquals("INFEASIBLE", result.diagnosticsReport().outcomeClassification(),
                "Expected INFEASIBLE classification from OR-Tools Phase 1, got: " + result.diagnosticsReport().outcomeClassification());
        assertNotNull(result.telemetry());
        assertEquals("INFEASIBLE", result.telemetry().phase1Status());
        assertFalse(result.diagnosticsReport().assumptionCoreConstraints().isEmpty(),
                "OR-Tools assumption tracking must extract at least H1 in sufficient UNSAT subset");
        assertTrue(result.diagnosticsReport().assumptionCoreConstraints().stream().anyMatch(s -> s.startsWith("H1")),
                "Assumption core must cite H1 contention, got: " + result.diagnosticsReport().assumptionCoreConstraints());
        assertNotNull(result.diagnosticsReport().assumptionCoreNote());
    }

    @Test
    public void testSolverOutcomeClassificationBoundaries() {
        assertEquals("CANCELLED", CpSatTimetableSolver.classifyFailureStatus(CpSolverStatus.UNKNOWN, 0.2, 60, true));
        assertEquals("INFEASIBLE", CpSatTimetableSolver.classifyFailureStatus(CpSolverStatus.INFEASIBLE, 0.1, 60, false));
        assertEquals("MODEL_INVALID", CpSatTimetableSolver.classifyFailureStatus(CpSolverStatus.MODEL_INVALID, 0.0, 60, false));
        assertEquals("TIMEOUT", CpSatTimetableSolver.classifyFailureStatus(CpSolverStatus.UNKNOWN, 59.8, 60, false));
        assertEquals("UNKNOWN", CpSatTimetableSolver.classifyFailureStatus(CpSolverStatus.UNKNOWN, 0.2, 60, false));
    }

    @Test
    public void testHttpSolveCancellationAndDiagnosticsPreservation(@TempDir Path tempDir) throws Exception {
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(tempDir.resolve("school-config.yaml").toFile());
        server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        try {
            // 1. Health endpoint must report actual OR-Tools version 9.11.4210
            HttpResponse<String> healthResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, healthResp.statusCode());
            JsonNode healthJson = mapper.readTree(healthResp.body());
            assertEquals("9.11.4210", healthJson.get("solver").get("version").asText());

            // 2. Diagnostics before any solve
            HttpResponse<String> preDiagResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/solve/diagnostics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, preDiagResp.statusCode());
            JsonNode preDiagJson = mapper.readTree(preDiagResp.body());
            assertFalse(preDiagJson.get("available").asBoolean());
            assertEquals("IDLE", preDiagJson.get("jobStatus").asText());

            // 3. Start default preset solve and test cancellation cleanly (or verify outcome)
            HttpResponse<String> startResp = client.send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(server.getBaseUrl() + "/api/solve/start"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"preset\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(202, startResp.statusCode());

            // Wait briefly for RUNNING state, then cancel immediately
            String statusText = "RUNNING";
            long waitDeadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < waitDeadline) {
                HttpResponse<String> st = client.send(
                        HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/solve/status")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                statusText = mapper.readTree(st.body()).get("status").asText();
                if ("RUNNING".equals(statusText)) {
                    break;
                }
                Thread.sleep(25);
            }

            if ("RUNNING".equals(statusText)) {
                HttpResponse<String> cancelResp = client.send(
                        HttpRequest.newBuilder()
                                .uri(URI.create(server.getBaseUrl() + "/api/solve/cancel"))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(200, cancelResp.statusCode());
                assertEquals("CANCELLED", mapper.readTree(cancelResp.body()).get("status").asText());

                // Give background worker thread a moment to unwind and confirm CANCELLED is NOT overwritten to FAILED
                Thread.sleep(500);
                HttpResponse<String> postCancelStatus = client.send(
                        HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/solve/status")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                JsonNode postCancelJson = mapper.readTree(postCancelStatus.body());
                assertEquals("CANCELLED", postCancelJson.get("status").asText());
                assertEquals("CANCELLED", postCancelJson.get("outcomeClassification").asText());
                assertTrue(postCancelJson.get("hasDiagnostics").asBoolean());

                HttpResponse<String> cancelDiagResp = client.send(
                        HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/solve/diagnostics")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                JsonNode cancelDiagJson = mapper.readTree(cancelDiagResp.body());
                assertTrue(cancelDiagJson.get("available").asBoolean());
                assertEquals("CANCELLED", cancelDiagJson.get("outcomeClassification").asText());
            }

            // 4. Now inject an isolated valid generated result into server and verify summary exposes telemetry + outcome
            ManualTimetableModel validModel = createIsolatedModel(tempDir.resolve("valid-http"), 5, 5, 1, 4);
            Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
            Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
            validModel.addSubject(math);
            validModel.addSubject(eng);
            SchoolClass c5a = validModel.getGeneratedClasses().get(0);
            ManualTimetableModel.ProfessorEntry tp1 = new ManualTimetableModel.ProfessorEntry("Prof HTTP", "TH1", false);
            tp1.setClassTeacherOf(c5a);
            tp1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 12));
            ManualTimetableModel.ProfessorEntry tp2 = new ManualTimetableModel.ProfessorEntry("Prof HTTP2", "TH2", false);
            tp2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(c5a), 12));
            validModel.addProfessor(tp1);
            validModel.addProfessor(tp2);

            TimetableService.GenerationResult genRes = TimetableService.generate(validModel, null);
            assertTrue(genRes.isSuccess());
            server.setLatestResult(genRes);

            HttpResponse<String> sumResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/schedule/summary")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, sumResp.statusCode());
            JsonNode sumJson = mapper.readTree(sumResp.body());
            assertTrue(sumJson.get("available").asBoolean());
            assertTrue(sumJson.has("outcomeClassification"));
            assertTrue(sumJson.has("telemetry"));
            assertTrue(sumJson.get("telemetry").get("phase1Variables").asLong() > 0);
        } finally {
            server.stop(0);
        }
    }
}
