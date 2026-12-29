package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.ScheduleAnalyticsService;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.TimetableService;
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
 * Phase 2.3 regression tests verifying ScheduleAnalyticsService and /api/analytics/* endpoints:
 * - Null / missing schedule & empty schedule zero-division safety
 * - Exact separation of internal idle gaps vs edge free periods & recess-reset consecutive runs
 * - Class, teacher, subject, workload, and substitution matrix accuracy
 * - Revision-keyed cache invalidation after manual swap edit / undo
 * - Sub-100ms computation budget on full 26-class (1,248-slot) dataset
 */
public class ScheduleAnalyticsServiceTest {

    private static final ObjectMapper mapper = new ObjectMapper();

    @Test
    public void testNullAndEmptyScheduleAnalyticsSafety(@TempDir Path tempDir) throws Exception {
        assertNull(ScheduleAnalyticsService.analyze(1L, false, null));

        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(tempDir.resolve("school-config.yaml").toFile());
        server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            HttpResponse<String> sumResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/summary")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, sumResp.statusCode());
            JsonNode sumJson = mapper.readTree(sumResp.body());
            assertEquals("SUCCESS", sumJson.get("status").asText());
            assertFalse(sumJson.get("available").asBoolean());

            for (String ep : List.of("/api/analytics/classes", "/api/analytics/teachers", "/api/analytics/subjects", "/api/analytics/workload")) {
                HttpResponse<String> r = client.send(
                        HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + ep)).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(404, r.statusCode(), "Missing schedule should return 404 for " + ep);
                assertFalse(mapper.readTree(r.body()).get("available").asBoolean());
            }
        } finally {
            server.stop(0);
        }

        // Empty schedule inside valid GenerationResult must not throw or produce NaN
        ManualTimetableModel emptyModel = new ManualTimetableModel();
        emptyModel.setStandardsRange(5, 5);
        emptyModel.setDivisionCount(5, 1);
        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        emptyModel.addSubject(math);
        SchoolClass c5a = emptyModel.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry p = new ManualTimetableModel.ProfessorEntry("Prof Empty", "TE", false);
        p.setClassTeacherOf(c5a);
        p.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 10));
        emptyModel.addProfessor(p);

        SchoolConfig cfg = emptyModel.getStructureConfig();
        cfg.setOutputDir(tempDir.toString());
        AllocationReconciler.ReconciliationResult rec = emptyModel.toReconciliationResult(cfg);
        Schedule emptySched = new Schedule(Collections.emptyList());
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(emptySched, rec, cfg, Collections.emptyList());
        TimetableService.GenerationResult gen = new TimetableService.GenerationResult(
                true, null, emptySched, rec, val, cfg, tempDir.toFile(), null, null, null, null, 0.01,
                null, null, null, null
        );

        ScheduleAnalyticsService.AnalyticsBundle bundle = ScheduleAnalyticsService.analyze(1L, false, gen);
        assertNotNull(bundle);
        assertEquals(0.0, bundle.overview().overallClassOccupancyPercent());
        assertEquals(1, bundle.overview().unscheduledAllocationCount());
        assertEquals(10, bundle.overview().totalUnscheduledPeriods());
        assertFalse(Double.isNaN(bundle.overview().averageTeacherWeeklyLoad()));
        assertFalse(Double.isNaN(bundle.overview().teacherLoadStdDev()));
    }

    @Test
    public void testInternalIdleGapEdgeFreeInvariantAndRecessConsecutiveRun(@TempDir Path tempDir) {
        // Mon-Fri 8 periods (recess after 4), Sat 4 periods (no recess) => 44 slots/week
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 1);
        for (Day d : Day.values()) {
            if (d == Day.SATURDAY) {
                model.setDailyPeriods(d, 4);
                model.setDailyRecessEnabled(d, false);
            } else {
                model.setDailyPeriods(d, 8);
                model.setDailyRecessEnabled(d, true);
                model.setDailyRecessOverride(d, 4);
            }
        }
        model.setWeeklyRequiredPeriodsPerClass(44);
        // Synthetic 4-teacher fixture (14/14/12/4 across 6 days) predates H11/H12
        model.setHardConstraintEnabled("H11", false);
        model.setHardConstraintEnabled("H12", false);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(eng);

        SchoolClass c5a = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry tGap = new ManualTimetableModel.ProfessorEntry("Prof Gap", "TGAP", false);
        tGap.setClassTeacherOf(c5a);
        tGap.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 9));

        ManualTimetableModel.ProfessorEntry tFill = new ManualTimetableModel.ProfessorEntry("Prof Fill", "TFILL", false);
        tFill.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(c5a), 35));

        ManualTimetableModel.ProfessorEntry tReserve = new ManualTimetableModel.ProfessorEntry("Reserve Faculty", "TRES", true);

        model.addProfessor(tGap);
        model.addProfessor(tFill);
        model.addProfessor(tReserve);

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setOutputDir(tempDir.toString());
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        TeachingAllocation aGap = rec.allocations().stream().filter(a -> a.getTeacher().getCode().equals("TGAP")).findFirst().orElseThrow();
        TeachingAllocation aFill = rec.allocations().stream().filter(a -> a.getTeacher().getCode().equals("TFILL")).findFirst().orElseThrow();

        // Schedule TGAP on:
        // MONDAY: P1, P3, P4, P7 -> span [1..7]=7 -> internal gaps = 3 (P2, P5, P6), edge free = 1 (P8)
        // TUESDAY: P3, P4, P5, P6 -> across recess(after 4) -> 2 consecutive sessions of length 2, internal gaps = 0, edge free = 4 (P1,P2,P7,P8)
        // WED/THU/FRI: 0 periods -> edge free = 24
        // SATURDAY (4p): P1 -> internal gaps = 0, edge free = 3 (P2,P3,P4)
        List<ScheduleAssignment> assigns = new ArrayList<>();
        Set<Integer> monGapPeriods = Set.of(1, 3, 4, 7);
        Set<Integer> tueGapPeriods = Set.of(3, 4, 5, 6);
        for (Day d : cfg.getDays()) {
            int pDay = cfg.getDailyPeriods(d);
            for (int p = 1; p <= pDay; p++) {
                boolean isGap = (d == Day.MONDAY && monGapPeriods.contains(p))
                        || (d == Day.TUESDAY && tueGapPeriods.contains(p))
                        || (d == Day.SATURDAY && p == 1);
                TeachingAllocation alloc = isGap ? aGap : aFill;
                assigns.add(new ScheduleAssignment(c5a, new TimeSlot(d, cfg.getPeriods().get(p)), alloc.getTeacher(), alloc.getSubject(), alloc));
            }
        }
        Schedule sched = new Schedule(assigns);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(sched, rec, cfg, Collections.emptyList());
        TimetableService.GenerationResult gen = new TimetableService.GenerationResult(
                true, null, sched, rec, val, cfg, tempDir.toFile(), null, null, null, null, 0.02,
                null, null, null, null
        );

        ScheduleAnalyticsService.AnalyticsBundle bundle = ScheduleAnalyticsService.analyze(1L, false, gen);
        ScheduleAnalyticsService.TeacherAnalyticsItem gapMetrics = bundle.teachers().stream()
                .filter(t -> "TGAP".equals(t.teacherCode()))
                .findFirst().orElseThrow();

        assertEquals(9, gapMetrics.scheduledWeeklyPeriods());
        assertEquals(3, gapMetrics.internalIdleGaps(), "Monday P2, P5, P6 are internal gaps strictly between first and last lectures");
        assertEquals(32, gapMetrics.edgeFreePeriods(), "Mon(1) + Tue(4) + Wed-Fri(24) + Sat(3) = 32 edge free periods");
        assertEquals(35, gapMetrics.totalFreePeriods(), "44 weekly slots - 9 taught = 35 total free periods");
        assertEquals(44, gapMetrics.scheduledWeeklyPeriods() + gapMetrics.internalIdleGaps() + gapMetrics.edgeFreePeriods());
        assertEquals(2, gapMetrics.maxConsecutivePeriodsObserved(), "Recess between P4 & P5 splits Tuesday P3..P6 into two runs of length 2");
        assertEquals(3, gapMetrics.twoPeriodConsecutiveSessionCount(), "Mon(P3-P4) + Tue(P3-P4, P5-P6) = 3 two-period runs");
        assertEquals(List.of(2, 5, 6, 8), gapMetrics.freePeriodsByDay().get("MONDAY"));
        assertEquals(List.of(2, 3, 4), gapMetrics.freePeriodsByDay().get("SATURDAY"));

        // Reserve teacher check
        ScheduleAnalyticsService.TeacherAnalyticsItem resMetrics = bundle.teachers().stream()
                .filter(t -> "TRES".equals(t.teacherCode()))
                .findFirst().orElseThrow();
        assertEquals(0, resMetrics.scheduledWeeklyPeriods());
        assertEquals(0, resMetrics.internalIdleGaps());
        assertEquals(44, resMetrics.edgeFreePeriods());
    }

    @Test
    public void testHttpAnalyticsEndpointsAndEditCacheInvalidation(@TempDir Path tempDir) throws Exception {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 1);
        for (Day d : Day.values()) {
            if (d == Day.SATURDAY) {
                model.setDailyPeriods(d, 4);
                model.setDailyRecessEnabled(d, false);
            } else {
                model.setDailyPeriods(d, 8);
                model.setDailyRecessEnabled(d, true);
                model.setDailyRecessOverride(d, 4);
            }
        }
        model.setWeeklyRequiredPeriodsPerClass(44);
        // Synthetic 4-teacher fixture (14/14/12/4 across 6 days) predates H11/H12
        model.setHardConstraintEnabled("H11", false);
        model.setHardConstraintEnabled("H12", false);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(eng);
        model.addSubject(sci);
        model.addSubject(art);

        SchoolClass c5a = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t1 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T1", false);
        t1.setClassTeacherOf(c5a);
        t1.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 14));
        ManualTimetableModel.ProfessorEntry t2 = new ManualTimetableModel.ProfessorEntry("Teacher Two", "T2", false);
        t2.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(c5a), 14));
        ManualTimetableModel.ProfessorEntry t3 = new ManualTimetableModel.ProfessorEntry("Teacher Three", "T3", false);
        t3.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(c5a), 12));
        ManualTimetableModel.ProfessorEntry t4 = new ManualTimetableModel.ProfessorEntry("Teacher Art", "T4", false);
        t4.addAllocation(new ManualTimetableModel.AllocationEntry(art, List.of(c5a), 4));
        ManualTimetableModel.ProfessorEntry tRes = new ManualTimetableModel.ProfessorEntry("Reserve", "TRES", true);

        model.addProfessor(t1);
        model.addProfessor(t2);
        model.addProfessor(t3);
        model.addProfessor(t4);
        model.addProfessor(tRes);

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setOutputDir(tempDir.toString());
        cfg.setTimeLimitSeconds(10);
        TimetableService.GenerationResult gen = TimetableService.generate(model, null);
        assertTrue(gen.isSuccess(), "4-teacher 44-period fixture should generate cleanly");
        Schedule initSchedule = gen.schedule();
        AllocationReconciler.ReconciliationResult rec = gen.reconciliationResult();
        ScheduleValidator.ScheduleValidationResult val = gen.validationResult();

        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(tempDir.resolve("school-config.yaml").toFile());
        server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        try {
            server.setLatestResult(new TimetableService.GenerationResult(
                    true, null, initSchedule, rec, val, cfg, tempDir.toFile(),
                    new File(tempDir.toFile(), "timetable.xlsx"),
                    new File(tempDir.toFile(), "student_timetable.csv"),
                    new File(tempDir.toFile(), "teacher_timetable.csv"),
                    new File(tempDir.toFile(), "pdf"),
                    0.05, null, null, null, null
            ));

            // 1. Summary endpoint
            HttpResponse<String> sumResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/summary")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, sumResp.statusCode());
            JsonNode sumJson = mapper.readTree(sumResp.body());
            assertTrue(sumJson.get("available").asBoolean());
            assertEquals(1L, sumJson.get("revision").asLong());
            assertEquals(44, sumJson.get("summary").get("totalScheduledSlots").asInt());
            assertEquals(4, sumJson.get("summary").get("activeTeachers").asInt());
            assertEquals(1, sumJson.get("summary").get("reserveTeachers").asInt());

            // 2. Class analytics filter (supports 5-A, V/A, VA)
            HttpResponse<String> clsResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/classes?id=5-A")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, clsResp.statusCode());
            JsonNode clsNode = mapper.readTree(clsResp.body()).get("classAnalytics");
            assertEquals("VA", clsNode.get("classId").asText());
            assertEquals("5-A", clsNode.get("standardDivisionName").asText());
            assertEquals("V/A", clsNode.get("displayName").asText());
            assertEquals(44, clsNode.get("scheduledSlots").asInt());
            assertEquals(0, clsNode.get("freePeriods").asInt());

            HttpResponse<String> clsDisplayResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/classes?id=V%2FA")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, clsDisplayResp.statusCode());

            // 3. Teacher analytics filter + missing code 404
            HttpResponse<String> tchResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/teachers?code=T1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, tchResp.statusCode());
            assertEquals(14, mapper.readTree(tchResp.body()).get("teacherAnalytics").get("scheduledWeeklyPeriods").asInt());

            HttpResponse<String> badTch = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/teachers?code=UNKNOWN")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(404, badTch.statusCode());

            // 4. Subjects & Workload endpoints
            HttpResponse<String> subResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/subjects")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, subResp.statusCode());
            assertEquals(4, mapper.readTree(subResp.body()).get("subjects").size());

            HttpResponse<String> wkResp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/workload")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, wkResp.statusCode());
            JsonNode wkNode = mapper.readTree(wkResp.body()).get("workload");
            assertTrue(wkNode.get("slotAvailability").size() > 0);
            assertTrue(wkNode.get("slotAvailability").get(0).get("reserveTeacherCodes").toString().contains("TRES"));

            // 5. Perform a valid manual edit advancing revision -> analytics cache must invalidate & update revision
            ScheduleEditorService.EditApplyOutcome apply = null;
            for (int p = 2; p <= 8 && apply == null; p++) {
                var dests = server.getEditorService().evaluateDestinations("5-A", "MONDAY", p).destinations();
                final int srcP = p;
                var valid = dests.stream()
                        .filter(d -> d.isValid() && !"SOURCE".equals(d.classification())
                                && !(d.day().equalsIgnoreCase("MONDAY") && d.period() == srcP))
                        .findFirst()
                        .orElse(null);
                if (valid != null) {
                    apply = server.getEditorService().applySwapEdit("5-A", "MONDAY", srcP, valid.day(), valid.period(), 1L);
                }
            }
            assertNotNull(apply, "Expected at least one valid swap on Monday P2..P8");
            assertTrue(apply.accepted());

            HttpResponse<String> rev2Resp = client.send(
                    HttpRequest.newBuilder().uri(URI.create(server.getBaseUrl() + "/api/analytics/summary")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, rev2Resp.statusCode());
            assertEquals(2L, mapper.readTree(rev2Resp.body()).get("revision").asLong());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testProduction26ClassAnalyticsCompletesWithinBudgetAndHoldsInvariants(@TempDir Path tempDir) {
        ManualTimetableModel prodModel = new ManualTimetableModel() {
            @Override
            public SchoolConfig getStructureConfig() {
                SchoolConfig cfg = super.getStructureConfig();
                cfg.setOutputDir(tempDir.toString());
                cfg.setTimeLimitSeconds(20);
                return cfg;
            }
        };
        prodModel.loadDefaultSchoolPreset();

        TimetableService.GenerationResult gen = TimetableService.generate(prodModel, null);
        assertTrue(gen.isSuccess(), "Production preset generation must succeed: " + gen.errorMessage());

        // Warm once then measure steady-state & cold performance within 100ms
        ScheduleAnalyticsService.AnalyticsBundle warm = ScheduleAnalyticsService.analyze(1L, false, gen);
        ScheduleAnalyticsService.AnalyticsBundle bundle = ScheduleAnalyticsService.analyze(1L, false, gen);
        assertNotNull(warm);
        assertNotNull(bundle);
        assertEquals(26, bundle.overview().totalClasses());
        assertEquals(1248, bundle.overview().totalScheduledSlots());
        assertEquals(0, bundle.overview().totalUnscheduledPeriods());
        assertTrue(bundle.overview().allHardConstraintsPassed());
        assertNotNull(gen.telemetry());
        if (gen.telemetry().objectiveValue() != null) {
            assertEquals(bundle.overview().totalSoftPenalty(), Math.round(gen.telemetry().objectiveValue()),
                    "Phase 2 OR-Tools objectiveValue must equal validator totalSoftPenalty even on FEASIBLE time-limited solves");
        }
        assertTrue(bundle.computationDurationMs() < 100.0,
                "Expected full 26-class analytics computation under 100ms, got: " + bundle.computationDurationMs() + "ms");

        for (ScheduleAnalyticsService.TeacherAnalyticsItem t : bundle.teachers()) {
            assertEquals(t.totalAvailableSlotsPerWeek(),
                    t.scheduledWeeklyPeriods() + t.internalIdleGaps() + t.edgeFreePeriods(),
                    "Scheduled + internal gaps + edge free periods must equal total weekly slots for teacher " + t.teacherCode());
        }
    }
}
