package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.sat.CpSolverStatus;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.CpSatTimetableSolver;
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
 * Phase 2.2 regression tests verifying:
 * - S2 boolean coupling bugfix eliminates consecutive days for 2-period subjects when feasible
 * - Exact 1:1 parity between CP-SAT Phase 2 objective and ScheduleValidator S1+S2+S4 penalty
 * - S4 minor (+/-1) and major (>=2) deviation penalty attribution reconciles 100%
 * - S3, S5, S6 remain NOT_IMPLEMENTED / NOT_EVALUATED with 0 score impact and explicit spec-conflict metadata
 * - H1-H10 hard-constraint enforcement remains intact
 */
public class SoftObjectiveTransparencyTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    private ManualTimetableModel createSixDayModel(Path tempDir, int periodsPerDay) {
        ManualTimetableModel model = new ManualTimetableModel() {
            @Override
            public SchoolConfig getStructureConfig() {
                SchoolConfig cfg = super.getStructureConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(15);
                return cfg;
            }
        };
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 2);
        int weekly = 0;
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, periodsPerDay);
            weekly += periodsPerDay;
            model.setDailyRecessEnabled(d, true);
            model.setDailyRecessOverride(d, periodsPerDay / 2);
        }
        model.setWeeklyRequiredPeriodsPerClass(weekly);
        return model;
    }

    @Test
    public void testS2CouplingEliminatesConsecutiveDaysAndMatchesValidatorParity(@TempDir Path tempDir) throws Exception {
        ManualTimetableModel model = createSixDayModel(tempDir, 4); // 24 periods per class
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        Subject music = new Subject("MUSIC", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(eng);
        model.addSubject(sci);
        model.addSubject(art);
        model.addSubject(music);

        List<SchoolClass> classes = model.getGeneratedClasses();
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Prof A", "TA", false);
        t1.setClassTeacherOf(classes.get(0));
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, classes, 10));

        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Prof B", "TB", false);
        t2.setClassTeacherOf(classes.get(1));
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, classes, 8));

        ManualTimetableModel.ProfessorEntry t3 = new ManualTimetableModel.ProfessorEntry("Prof C", "TC", false);
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(sci, classes, 2)); // 2-period subject
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(art, classes, 2)); // 2-period subject
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(music, classes, 2)); // 2-period subject

        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(t3);

        model.setSoftConstraintWeight("S1", 100);
        model.setSoftConstraintWeight("S2", 200);
        model.setSoftConstraintWeight("S4", 40);

        SchoolConfig cfg = model.getStructureConfig();
        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult(cfg);
        CpSatTimetableSolver.SolverResult solverResult = CpSatTimetableSolver.solve(recResult, cfg);

        assertNotNull(solverResult.schedule());
        assertTrue(solverResult.status() == CpSolverStatus.OPTIMAL || solverResult.status() == CpSolverStatus.FEASIBLE);

        ScheduleValidator.ScheduleValidationResult valResult = ScheduleValidator.validate(
                solverResult.schedule(), recResult, cfg, Collections.emptyList()
        );
        assertTrue(valResult.allHardConstraintsPassed(), "All H1-H10 hard constraints must pass");

        ScheduleValidator.ConstraintCheck s2Check = valResult.checks().stream()
                .filter(c -> "S2".equals(c.constraintId()))
                .findFirst().orElseThrow();
        assertEquals(0, s2Check.violationCount(),
                "With fixed S2 coupling, all 2-period subjects should avoid consecutive days when feasible");
        assertEquals(0, s2Check.penaltyScore());
        assertEquals("IMPLEMENTED_AND_EVALUATED", s2Check.implementationStatus());
        assertTrue(s2Check.activeInSolver());

        // Exact objective parity between CP-SAT Phase 2 and ScheduleValidator
        if (solverResult.telemetry() != null
                && ("OPTIMAL".equals(solverResult.telemetry().phase2Status())
                || "FEASIBLE".equals(solverResult.telemetry().phase2Status()))) {
            assertEquals(valResult.totalSoftPenalty(), Math.round(solverResult.objectiveValue()),
                    "CP-SAT Phase 2 objectiveValue must match ScheduleValidator totalSoftPenalty 1:1");
        }
    }

    @Test
    public void testS4MinorAndMajorDeviationAttributionAndPenaltyReconciliation(@TempDir Path tempDir) {
        ManualTimetableModel model = createSixDayModel(tempDir, 2); // 12 slots/class across 6 days
        model.setDivisionCount(5, 1);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);

        SchoolClass c5a = model.getGeneratedClasses().get(0);
        // Teacher T1 teaches 8 periods (avgDaily = round(8/6) = 1), T2 teaches 4 periods (<=6 excluded from S4)
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Prof S4", "TS4", false);
        t1.setClassTeacherOf(c5a);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 8));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Prof Bal", "TBAL", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(c5a), 4));
        model.addProfessor(t1);
        model.addProfessor(t2);

        SchoolConfig cfg = model.getStructureConfig();
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);
        TeachingAllocation aMath = rec.allocations().stream().filter(a -> a.getSubject().equals(math)).findFirst().orElseThrow();
        TeachingAllocation aEng = rec.allocations().stream().filter(a -> a.getSubject().equals(eng)).findFirst().orElseThrow();

        // Build schedule where Monday has 2 maths (dev=1), Tuesday has 2 maths (dev=1), Wed..Sat have 1 each (dev=0)
        List<ScheduleAssignment> assigns = new ArrayList<>();
        Day[] days = cfg.getDays().toArray(new Day[0]);
        for (int d = 0; d < days.length; d++) {
            Day day = days[d];
            Period p1 = cfg.getPeriods().get(1);
            Period p2 = cfg.getPeriods().get(2);
            assigns.add(new ScheduleAssignment(c5a, new TimeSlot(day, p1), aMath.getTeacher(), math, aMath));
            if (d < 2) {
                assigns.add(new ScheduleAssignment(c5a, new TimeSlot(day, p2), aMath.getTeacher(), math, aMath));
            } else {
                assigns.add(new ScheduleAssignment(c5a, new TimeSlot(day, p2), aEng.getTeacher(), eng, aEng));
            }
        }
        Schedule schedule = new Schedule(assigns);

        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(schedule, rec, cfg, Collections.emptyList());
        ScheduleValidator.ConstraintCheck s4Check = val.checks().stream()
                .filter(c -> "S4".equals(c.constraintId()))
                .findFirst().orElseThrow();

        assertEquals(2, s4Check.violationCount(), "Two days deviate by +/-1 from daily mean 1");
        assertEquals(80, s4Check.penaltyScore(), "2 deviations * default weight 40 = 80");

        int s4DetailsPenaltySum = val.getSoftViolations().stream()
                .filter(v -> "S4".equals(v.constraintId()))
                .mapToInt(ScheduleValidator.ViolationDetail::penaltyScore)
                .sum();
        assertEquals(s4Check.penaltyScore(), s4DetailsPenaltySum,
                "Sum of S4 ViolationDetail penalties must reconcile 100% with S4 ConstraintCheck penaltyScore");
        assertTrue(val.getSoftViolations().stream()
                .filter(v -> "S4".equals(v.constraintId()))
                .allMatch(v -> v.constraintName().contains("Minor +/-1")));
    }

    @Test
    public void testS3S5S6RemainNotImplementedAcrossValidatorAndHttpApi(@TempDir Path tempDir) throws Exception {
        ManualTimetableModel model = createSixDayModel(tempDir, 2);
        model.setDivisionCount(5, 1);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Prof Only", "TONLY", false);
        t1.setClassTeacherOf(sc);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 12));
        model.addProfessor(t1);

        SchoolConfig cfgLow = model.getStructureConfig();
        SchoolConfig cfgHigh = model.getStructureConfig();
        cfgHigh.setSoftConstraintWeight("S3", 500);
        cfgHigh.setSoftConstraintWeight("S5", 500);
        cfgHigh.setSoftConstraintWeight("S6", 500);

        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfgLow);
        CpSatTimetableSolver.SolverResult res = CpSatTimetableSolver.solve(rec, cfgLow);

        ScheduleValidator.ScheduleValidationResult valLow = ScheduleValidator.validate(res.schedule(), rec, cfgLow, Collections.emptyList());
        ScheduleValidator.ScheduleValidationResult valHigh = ScheduleValidator.validate(res.schedule(), rec, cfgHigh, Collections.emptyList());
        assertEquals(valLow.totalSoftPenalty(), valHigh.totalSoftPenalty(),
                "Changing S3/S5/S6 weights must have ZERO impact on soft penalty");

        for (String id : List.of("S3", "S5", "S6")) {
            ScheduleValidator.ConstraintCheck chk = valHigh.checks().stream()
                    .filter(c -> id.equals(c.constraintId()))
                    .findFirst().orElseThrow();
            assertEquals("NOT_EVALUATED", chk.status());
            assertEquals("NOT_IMPLEMENTED", chk.implementationStatus());
            assertFalse(chk.activeInSolver());
            assertEquals(0, chk.penaltyScore());
            assertNotNull(chk.definitionNote());
            assertTrue(chk.definitionNote().contains("CONSTRAINTS.md"));
        }

        // Verify HTTP /api/constraints metadata honesty
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(tempDir.resolve("school-config.yaml").toFile());
        server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            HttpResponse<String> resp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/constraints")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, resp.statusCode());
            JsonNode soft = mapper.readTree(resp.body()).get("constraints").get("softConstraints");

            for (String activeId : List.of("S1", "S2", "S4")) {
                assertEquals("IMPLEMENTED_AND_EVALUATED", soft.get(activeId).get("implementationStatus").asText());
                assertTrue(soft.get(activeId).get("activeInSolver").asBoolean());
                assertFalse(soft.get(activeId).get("hasDefinitionConflict").asBoolean());
            }
            for (String unimplId : List.of("S3", "S5", "S6")) {
                assertEquals("NOT_IMPLEMENTED", soft.get(unimplId).get("implementationStatus").asText());
                assertFalse(soft.get(unimplId).get("activeInSolver").asBoolean());
                assertTrue(soft.get(unimplId).get("hasDefinitionConflict").asBoolean());
                assertNotNull(soft.get(unimplId).get("specConflictNote").asText());
            }
        } finally {
            server.stop(0);
        }
    }
}
