package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.ortools.sat.CpSolverStatus;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
 * Controlled reproduction and verification suite for optional hard-constraint toggles.
 * Tests configuration, persistence, server API propagation, input validation, solver enforcement,
 * validator reporting, and consecutive generation cycles.
 */
public class OptionalHardConstraintToggleTest {

    private static TimetableHttpServer server;
    private static HttpClient httpClient;
    private static final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    public static void setUpServer() throws Exception {
        server = new TimetableHttpServer(0);
        server.start();
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    @AfterAll
    public static void tearDownServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void testMandatoryConstraintsCannotBeDisabled() {
        SchoolConfig config = SchoolConfig.createDefault();
        ManualTimetableModel model = new ManualTimetableModel();

        // H3, H4, H9 are strictly mandatory
        for (String id : List.of("H3", "H4", "H9")) {
            assertTrue(SchoolConfig.isHardConstraintMandatory(id), id + " must be recognized as mandatory");
            assertThrows(IllegalArgumentException.class, () -> config.setHardConstraintEnabled(id, false));
            assertThrows(IllegalArgumentException.class, () -> model.setHardConstraintEnabled(id, false));
            assertTrue(config.isHardConstraintEnabled(id), id + " must remain enabled in SchoolConfig");
            assertTrue(model.isHardConstraintEnabled(id), id + " must remain enabled in ManualTimetableModel");
        }
    }

    @Test
    public void testAllOptionalHardConstraintsCanBeToggledIndividually() {
        SchoolConfig config = SchoolConfig.createDefault();
        ManualTimetableModel model = new ManualTimetableModel();

        List<String> optionalIds = List.of("H1", "H2", "H5", "H6", "H7", "H8", "H10");
        for (String id : optionalIds) {
            assertFalse(SchoolConfig.isHardConstraintMandatory(id), id + " must be optional");

            // Toggle off in config
            config.setHardConstraintEnabled(id, false);
            assertFalse(config.isHardConstraintEnabled(id), id + " must report disabled in SchoolConfig");

            // Toggle on in config
            config.setHardConstraintEnabled(id, true);
            assertTrue(config.isHardConstraintEnabled(id), id + " must report enabled in SchoolConfig");

            // Toggle off in model
            model.setHardConstraintEnabled(id, false);
            assertFalse(model.isHardConstraintEnabled(id), id + " must report disabled in ManualTimetableModel");
            SchoolConfig built = model.buildSchoolConfig();
            assertFalse(built.isHardConstraintEnabled(id), id + " must propagate as disabled to built SchoolConfig");

            // Toggle on in model
            model.setHardConstraintEnabled(id, true);
            assertTrue(model.isHardConstraintEnabled(id), id + " must report enabled in ManualTimetableModel");
            SchoolConfig built2 = model.buildSchoolConfig();
            assertTrue(built2.isHardConstraintEnabled(id), id + " must propagate as enabled to built SchoolConfig");
        }
    }

    @Test
    public void testRepeatedTogglingBeforeGeneration() {
        ManualTimetableModel model = new ManualTimetableModel();

        // Rapid successive toggling: ON -> OFF -> ON -> OFF
        model.setHardConstraintEnabled("H1", false);
        model.setHardConstraintEnabled("H1", true);
        model.setHardConstraintEnabled("H1", false);
        assertFalse(model.isHardConstraintEnabled("H1"));
        assertFalse(model.buildSchoolConfig().isHardConstraintEnabled("H1"));

        model.setHardConstraintEnabled("H6", true);
        model.setHardConstraintEnabled("H6", false);
        model.setHardConstraintEnabled("H6", true);
        assertTrue(model.isHardConstraintEnabled("H6"));
        assertTrue(model.buildSchoolConfig().isHardConstraintEnabled("H6"));
    }

    @Test
    public void testPersistenceAndReloadRoundtripSnakeAndCamelCase(@TempDir Path tempDir) throws Exception {
        File configFile = tempDir.resolve("test-config.yaml").toFile();
        ManualTimetableModel model = new ManualTimetableModel();

        // Disable H1 and H8, set custom parameters
        model.setHardConstraintEnabled("H1", false);
        model.setHardConstraintEnabled("H8", false);
        model.setH2MaxContinuousLectures(3);
        model.setH5MaxConcurrentLabClasses(2);
        model.setH6ProhibitedPeriod(2);
        model.setH8MaxActivityPeriodsPerDay(3);

        boolean saved = model.persistScheduleToConfigFile(configFile);
        assertTrue(saved, "Configuration must persist cleanly to YAML");
        assertTrue(configFile.exists(), "Persisted YAML file must exist");

        // Reload via SchoolConfig.load
        SchoolConfig loaded = SchoolConfig.load(configFile.getAbsolutePath());
        assertFalse(loaded.isHardConstraintEnabled("H1"), "Persisted disabled H1 must be false on reload");
        assertFalse(loaded.isHardConstraintEnabled("H8"), "Persisted disabled H8 must be false on reload");
        assertTrue(loaded.isHardConstraintEnabled("H2"), "Enabled H2 must remain true");
        assertTrue(loaded.isHardConstraintEnabled("H3"), "Mandatory H3 must remain true");
        assertEquals(3, loaded.getH2MaxContinuousLectures());
        assertEquals(2, loaded.getH5MaxConcurrentLabClasses());
        assertEquals(2, loaded.getH6ProhibitedPeriod());
        assertEquals(3, loaded.getH8MaxActivityPeriodsPerDay());
    }

    @Test
    public void testServerConstraintsApiEndpoints() throws Exception {
        // 1. GET /api/constraints initially
        HttpRequest getReq = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/constraints"))
                .GET()
                .build();
        HttpResponse<String> getResp = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, getResp.statusCode());
        JsonNode getJson = mapper.readTree(getResp.body());
        assertEquals("SUCCESS", getJson.get("status").asText());
        assertTrue(getJson.has("constraints"));
        JsonNode hc = getJson.get("constraints").get("hardConstraints");
        assertTrue(hc.get("H1").get("enabled").asBoolean(), "H1 should be enabled initially");
        assertTrue(hc.get("H3").get("mandatory").asBoolean(), "H3 should be mandatory");

        // 2. POST /api/constraints disabling H1 and H6
        String updatePayload = """
                {
                  "hardConstraints": {
                    "H1": { "enabled": false },
                    "H6": { "enabled": false, "prohibitedPeriod": 2 }
                  }
                }
                """;
        HttpRequest postReq = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/constraints"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(updatePayload))
                .build();
        HttpResponse<String> postResp = httpClient.send(postReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, postResp.statusCode());
        JsonNode postJson = mapper.readTree(postResp.body());
        assertEquals("SUCCESS", postJson.get("status").asText());
        JsonNode updatedHc = postJson.get("constraints").get("hardConstraints");
        assertFalse(updatedHc.get("H1").get("enabled").asBoolean(), "H1 must now be disabled in response");
        assertFalse(updatedHc.get("H6").get("enabled").asBoolean(), "H6 must now be disabled in response");
        assertEquals(2, updatedHc.get("H6").get("prohibitedPeriod").asInt());

        // 3. Verify GET /api/constraints reflects disabled states
        HttpResponse<String> verifyGetResp = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
        JsonNode verifyGetJson = mapper.readTree(verifyGetResp.body());
        JsonNode vHc = verifyGetJson.get("constraints").get("hardConstraints");
        assertFalse(vHc.get("H1").get("enabled").asBoolean(), "H1 must remain disabled on subsequent GET");
        assertFalse(vHc.get("H6").get("enabled").asBoolean(), "H6 must remain disabled on subsequent GET");

        // 4. Disabling mandatory H3 via POST must return 400 Bad Request
        String badPayload = """
                {
                  "hardConstraints": {
                    "H3": { "enabled": false }
                  }
                }
                """;
        HttpRequest badReq = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/constraints"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(badPayload))
                .build();
        HttpResponse<String> badResp = httpClient.send(badReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, badResp.statusCode());

        // 5. Restore H1 and H6 to enabled
        String restorePayload = """
                {
                  "hardConstraints": {
                    "H1": { "enabled": true },
                    "H6": { "enabled": true, "prohibitedPeriod": 1 }
                  }
                }
                """;
        HttpRequest restoreReq = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/constraints"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(restorePayload))
                .build();
        HttpResponse<String> restoreResp = httpClient.send(restoreReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, restoreResp.statusCode());
    }

    @Test
    public void testInputValidatorRespectsH5Disabled() {
        SchoolConfig config = SchoolConfig.createDefault();
        // Create reconciliation result with Computer allocation
        ManualTimetableModel model = new ManualTimetableModel();
        model.loadDefaultSchoolPreset();
        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult();

        // When H5 is enabled, validate checks lab feasibility
        config.setHardConstraintEnabled("H5", true);
        List<InputValidator.ValidationCheckResult> checksEnabled = InputValidator.validate(recResult, config);
        boolean hasH5Check = checksEnabled.stream().anyMatch(c -> c.category().equals("H5_Computer_Lab_Feasibility"));
        assertTrue(hasH5Check, "H5 check must be present when H5 is enabled");

        // When H5 is disabled, lab exclusivity must not fail the pre-solve validation
        config.setHardConstraintEnabled("H5", false);
        List<InputValidator.ValidationCheckResult> checksDisabled = InputValidator.validate(recResult, config);
        long failedCount = checksDisabled.stream().filter(c -> c.status().equals("FAIL") && c.category().equals("H5_Computer_Lab_Feasibility")).count();
        assertEquals(0, failedCount, "Disabled H5 must never produce a FAIL in InputValidator");
    }

    @Test
    public void testScheduleValidatorReportsDisabledConstraintsCleanly() {
        ManualTimetableModel model = new ManualTimetableModel();
        model.loadDefaultSchoolPreset();
        SchoolConfig config = model.buildSchoolConfig();

        // Disable H1, H6, H8
        config.setHardConstraintEnabled("H1", false);
        config.setHardConstraintEnabled("H6", false);
        config.setHardConstraintEnabled("H8", false);

        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult();
        Schedule emptySchedule = new Schedule(Collections.emptyList());

        ScheduleValidator.ScheduleValidationResult valResult = ScheduleValidator.validate(
                emptySchedule, recResult, config, Collections.emptyList()
        );

        // Find checks for H1, H6, H8
        ScheduleValidator.ConstraintCheck h1Check = valResult.checks().stream().filter(c -> c.constraintId().equals("H1")).findFirst().orElse(null);
        ScheduleValidator.ConstraintCheck h6Check = valResult.checks().stream().filter(c -> c.constraintId().equals("H6")).findFirst().orElse(null);
        ScheduleValidator.ConstraintCheck h8Check = valResult.checks().stream().filter(c -> c.constraintId().equals("H8")).findFirst().orElse(null);

        assertNotNull(h1Check);
        assertEquals("DISABLED", h1Check.status());
        assertEquals(0, h1Check.violationCount());

        assertNotNull(h6Check);
        assertEquals("DISABLED", h6Check.status());
        assertEquals(0, h6Check.violationCount());

        assertNotNull(h8Check);
        assertEquals("DISABLED", h8Check.status());
        assertEquals(0, h8Check.violationCount());
    }

    @Test
    public void testConsecutiveSolverGenerationsWithToggledConstraints() throws Exception {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 6);
        model.setDivisionCount(5, 2);
        model.setDivisionCount(6, 2);

        for (Day d : Day.values()) {
            model.setDailyPeriods(d, d == Day.SATURDAY ? 4 : 8);
        }
        model.setWeeklyRequiredPeriodsPerClass(40);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sst = new Subject("SST", SubjectCategory.CORE_ACADEMIC, false);
        Subject comp = new Subject("COMP", SubjectCategory.LAB, true);
        Subject pe = new Subject("P.E", SubjectCategory.ACTIVITY, false);
        Subject art = new Subject("ART", SubjectCategory.ACTIVITY, false);

        model.addSubject(math);
        model.addSubject(sci);
        model.addSubject(eng);
        model.addSubject(sst);
        model.addSubject(comp);
        model.addSubject(pe);
        model.addSubject(art);

        List<SchoolClass> allClasses = model.getGeneratedClasses();

        ManualTimetableModel.ProfessorEntry pMath = new ManualTimetableModel.ProfessorEntry("Prof Mathematics", "T_MATH", false);
        pMath.addAllocation(new ManualTimetableModel.AllocationEntry(math, allClasses, 7));
        pMath.setClassTeacherOf(allClasses.get(0));

        ManualTimetableModel.ProfessorEntry pSci = new ManualTimetableModel.ProfessorEntry("Prof Science", "T_SCI", false);
        pSci.addAllocation(new ManualTimetableModel.AllocationEntry(sci, allClasses, 7));
        pSci.setClassTeacherOf(allClasses.get(1));

        ManualTimetableModel.ProfessorEntry pEng = new ManualTimetableModel.ProfessorEntry("Prof English", "T_ENG", false);
        pEng.addAllocation(new ManualTimetableModel.AllocationEntry(eng, allClasses, 7));
        pEng.setClassTeacherOf(allClasses.get(2));

        ManualTimetableModel.ProfessorEntry pSst = new ManualTimetableModel.ProfessorEntry("Prof SocialStudies", "T_SST", false);
        pSst.addAllocation(new ManualTimetableModel.AllocationEntry(sst, allClasses, 7));
        pSst.setClassTeacherOf(allClasses.get(3));

        ManualTimetableModel.ProfessorEntry pComp = new ManualTimetableModel.ProfessorEntry("Prof Computer", "T_COMP", false);
        pComp.addAllocation(new ManualTimetableModel.AllocationEntry(comp, allClasses, 4));

        ManualTimetableModel.ProfessorEntry pAct = new ManualTimetableModel.ProfessorEntry("Prof Activities", "T_ACT", false);
        pAct.addAllocation(new ManualTimetableModel.AllocationEntry(pe, allClasses, 4));
        pAct.addAllocation(new ManualTimetableModel.AllocationEntry(art, allClasses, 4));

        model.addProfessor(pMath);
        model.addProfessor(pSci);
        model.addProfessor(pEng);
        model.addProfessor(pSst);
        model.addProfessor(pComp);
        model.addProfessor(pAct);

        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult();

        // --- Generation 1: All constraints enabled by default ---
        SchoolConfig config1 = model.buildSchoolConfig();
        config1.setTimeLimitSeconds(15);
        assertTrue(config1.isHardConstraintEnabled("H6"));
        assertTrue(config1.isHardConstraintEnabled("H1"));

        CpSatTimetableSolver.SolverResult res1 = CpSatTimetableSolver.solve(recResult, config1);
        assertTrue(res1.status() == CpSolverStatus.OPTIMAL || res1.status() == CpSolverStatus.FEASIBLE,
                "Generation 1 with enabled constraints must be feasible/optimal");

        ScheduleValidator.ScheduleValidationResult val1 = ScheduleValidator.validate(
                res1.schedule(), recResult, config1, Collections.emptyList());
        assertTrue(val1.allHardConstraintsPassed(), "Generation 1 must satisfy all hard constraints");

        ScheduleValidator.ConstraintCheck h6Check1 = val1.checks().stream()
                .filter(c -> c.constraintId().equals("H6")).findFirst().orElseThrow();
        assertEquals("PASS", h6Check1.status(), "H6 must report PASS in Gen 1");
        assertEquals(0, h6Check1.violationCount());

        // --- Generation 2: Optional constraints H6 and H1 disabled ---
        model.setHardConstraintEnabled("H6", false);
        model.setHardConstraintEnabled("H1", false);
        SchoolConfig config2 = model.buildSchoolConfig();
        config2.setTimeLimitSeconds(15);
        assertFalse(config2.isHardConstraintEnabled("H6"));
        assertFalse(config2.isHardConstraintEnabled("H1"));

        CpSatTimetableSolver.SolverResult res2 = CpSatTimetableSolver.solve(recResult, config2);
        assertTrue(res2.status() == CpSolverStatus.OPTIMAL || res2.status() == CpSolverStatus.FEASIBLE,
                "Generation 2 with disabled constraints must be feasible/optimal");

        ScheduleValidator.ScheduleValidationResult val2 = ScheduleValidator.validate(
                res2.schedule(), recResult, config2, Collections.emptyList());
        assertTrue(val2.allHardConstraintsPassed(), "Generation 2 must satisfy all active hard constraints");

        ScheduleValidator.ConstraintCheck h6Check2 = val2.checks().stream()
                .filter(c -> c.constraintId().equals("H6")).findFirst().orElseThrow();
        assertEquals("DISABLED", h6Check2.status(), "H6 must report DISABLED in Gen 2");
        assertEquals(0, h6Check2.violationCount());

        ScheduleValidator.ConstraintCheck h1Check2 = val2.checks().stream()
                .filter(c -> c.constraintId().equals("H1")).findFirst().orElseThrow();
        assertEquals("DISABLED", h1Check2.status(), "H1 must report DISABLED in Gen 2");
        assertEquals(0, h1Check2.violationCount());

        // --- Generation 3: Re-enable H6 and H1 (roundtrip check) ---
        model.setHardConstraintEnabled("H6", true);
        model.setHardConstraintEnabled("H1", true);
        SchoolConfig config3 = model.buildSchoolConfig();
        config3.setTimeLimitSeconds(15);
        assertTrue(config3.isHardConstraintEnabled("H6"));
        assertTrue(config3.isHardConstraintEnabled("H1"));

        CpSatTimetableSolver.SolverResult res3 = CpSatTimetableSolver.solve(recResult, config3);
        assertTrue(res3.status() == CpSolverStatus.OPTIMAL || res3.status() == CpSolverStatus.FEASIBLE,
                "Generation 3 after re-enabling constraints must be feasible/optimal");

        ScheduleValidator.ScheduleValidationResult val3 = ScheduleValidator.validate(
                res3.schedule(), recResult, config3, Collections.emptyList());
        assertTrue(val3.allHardConstraintsPassed(), "Generation 3 must pass all hard constraints");

        ScheduleValidator.ConstraintCheck h6Check3 = val3.checks().stream()
                .filter(c -> c.constraintId().equals("H6")).findFirst().orElseThrow();
        assertEquals("PASS", h6Check3.status(), "H6 must report PASS in Gen 3");
    }
}
