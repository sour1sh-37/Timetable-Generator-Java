package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.reconciliation.ReconciliationReport;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.ScheduleEditorService;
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
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class ScheduleSynchronizationAndGroupingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HttpResponse<String> postModel(HttpClient client, String baseUrl, String json) throws Exception {
        return client.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/api/setup/model"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    @Test
    public void testWeekdayLectureAndRecessSyncIndependence(@TempDir Path tempDir) throws Exception {
        File cfgFile = tempDir.resolve("school-config.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(cfgFile);
        server.start();
        HttpClient client = HttpClient.newHttpClient();
        try {
            // 1. Weekday lecture sync ON rejects inconsistent counts
            HttpResponse<String> badLec = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":7,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":4},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":4,"WEDNESDAY":4,"THURSDAY":4,"FRIDAY":4,"SATURDAY":2},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":20,"WEDNESDAY":20,"THURSDAY":20,"FRIDAY":20,"SATURDAY":20},
                        "syncWeekdayLectures": true,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": false,
                        "recessAfterPeriod": 4,
                        "weeklyRequiredPeriodsPerClass": 43
                      }
                    }
                    """);
            assertEquals(400, badLec.statusCode(), badLec.body());
            assertTrue(badLec.body().contains("Inconsistent weekday lecture count"), badLec.body());

            // 2. Same lectures OFF, same recess ON -> differing counts accepted, recess stays synchronized
            HttpResponse<String> lecOffRecOn = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":7,"WEDNESDAY":6,"THURSDAY":8,"FRIDAY":7,"SATURDAY":4},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":3,"TUESDAY":3,"WEDNESDAY":3,"THURSDAY":3,"FRIDAY":3,"SATURDAY":2},
                        "dailyRecessDurations": {"MONDAY":25,"TUESDAY":25,"WEDNESDAY":25,"THURSDAY":25,"FRIDAY":25,"SATURDAY":15},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": false,
                        "recessAfterPeriod": 3,
                        "weeklyRequiredPeriodsPerClass": 40
                      }
                    }
                    """);
            assertEquals(200, lecOffRecOn.statusCode(), lecOffRecOn.body());
            SchoolConfig loaded1 = SchoolConfig.load(cfgFile.getAbsolutePath());
            assertFalse(loaded1.isSyncWeekdayLectures());
            assertTrue(loaded1.isSyncWeekdayRecess());
            assertEquals(7, loaded1.getDailyPeriods(Day.TUESDAY));
            assertEquals(6, loaded1.getDailyPeriods(Day.WEDNESDAY));
            assertEquals(25, loaded1.getRecessDuration(Day.MONDAY));
            assertEquals(15, loaded1.getRecessDuration(Day.SATURDAY));

            // 3. Same recess ON rejects differing recess duration across weekdays
            HttpResponse<String> badDur = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":7,"WEDNESDAY":6,"THURSDAY":8,"FRIDAY":7,"SATURDAY":4},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":3,"TUESDAY":3,"WEDNESDAY":3,"THURSDAY":3,"FRIDAY":3,"SATURDAY":2},
                        "dailyRecessDurations": {"MONDAY":25,"TUESDAY":30,"WEDNESDAY":25,"THURSDAY":25,"FRIDAY":25,"SATURDAY":15},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": false,
                        "recessAfterPeriod": 3,
                        "weeklyRequiredPeriodsPerClass": 40
                      }
                    }
                    """);
            assertEquals(400, badDur.statusCode(), badDur.body());
            assertTrue(badDur.body().contains("recess duration"), badDur.body());

            // 4. Same lectures ON, same recess OFF -> differing recess enabled/pos/duration accepted
            HttpResponse<String> lecOnRecOff = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":8,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":3},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":false,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":false,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":2,"WEDNESDAY":3,"THURSDAY":5,"FRIDAY":2,"SATURDAY":1},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":15,"WEDNESDAY":25,"THURSDAY":30,"FRIDAY":15,"SATURDAY":10},
                        "syncWeekdayLectures": true,
                        "syncWeekdayRecess": false,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": false,
                        "recessAfterPeriod": 4,
                        "weeklyRequiredPeriodsPerClass": 43
                      }
                    }
                    """);
            assertEquals(200, lecOnRecOff.statusCode(), lecOnRecOff.body());
            SchoolConfig loaded2 = SchoolConfig.load(cfgFile.getAbsolutePath());
            assertTrue(loaded2.isSyncWeekdayLectures());
            assertFalse(loaded2.isSyncWeekdayRecess());
            assertTrue(loaded2.isRecessEnabled(Day.MONDAY));
            assertFalse(loaded2.isRecessEnabled(Day.TUESDAY));
            assertEquals(3, loaded2.getRecessAfterPeriod(Day.WEDNESDAY));
            assertEquals(30, loaded2.getRecessDuration(Day.THURSDAY));
            assertEquals(10, loaded2.getRecessDuration(Day.SATURDAY));

            // 5. buildSchoolConfig preserves independent per-day durations (no clobber bug)
            SchoolConfig built = server.getActiveModel().buildSchoolConfig();
            assertEquals(20, built.getRecessDuration(Day.MONDAY));
            assertEquals(25, built.getRecessDuration(Day.WEDNESDAY));
            assertEquals(30, built.getRecessDuration(Day.THURSDAY));
            assertEquals(10, built.getRecessDuration(Day.SATURDAY));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testSaturdaySynchronizationCombinationsAndSourceValidation(@TempDir Path tempDir) throws Exception {
        File cfgFile = tempDir.resolve("school-config.yaml").toFile();
        TimetableHttpServer server = new TimetableHttpServer(0);
        server.setConfigFile(cfgFile);
        server.start();
        HttpClient client = HttpClient.newHttpClient();
        try {
            // A. Saturday lecture sync ON with weekday lecture sync OFF & missing source -> HTTP 400
            HttpResponse<String> missingLecSrc = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":6,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":6},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":4,"WEDNESDAY":4,"THURSDAY":4,"FRIDAY":4,"SATURDAY":2},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": true,
                        "syncSaturdayRecess": false,
                        "saturdayLecturesSourceDay": null
                      }
                    }
                    """);
            assertEquals(400, missingLecSrc.statusCode(), missingLecSrc.body());
            assertTrue(missingLecSrc.body().contains("reference day"), missingLecSrc.body());

            // B. Invalid source day "SATURDAY" -> HTTP 400
            HttpResponse<String> invalidSrc = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":6,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":6},
                        "syncWeekdayLectures": false,
                        "syncSaturdayLectures": true,
                        "saturdayLecturesSourceDay": "SATURDAY"
                      }
                    }
                    """);
            assertEquals(400, invalidSrc.statusCode(), invalidSrc.body());

            // C. Sat lectures ON (source TUESDAY=6), Sat recess OFF -> 200 OK
            HttpResponse<String> satLecOnly = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":6,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":6},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":false},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":4,"WEDNESDAY":4,"THURSDAY":4,"FRIDAY":4,"SATURDAY":2},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":20,"WEDNESDAY":20,"THURSDAY":20,"FRIDAY":20,"SATURDAY":15},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": true,
                        "syncSaturdayRecess": false,
                        "saturdayLecturesSourceDay": "TUESDAY",
                        "saturdayRecessSourceDay": null
                      }
                    }
                    """);
            assertEquals(200, satLecOnly.statusCode(), satLecOnly.body());
            SchoolConfig cfg1 = SchoolConfig.load(cfgFile.getAbsolutePath());
            assertTrue(cfg1.isSyncSaturdayLectures());
            assertFalse(cfg1.isSyncSaturdayRecess());
            assertEquals(Day.TUESDAY, cfg1.getSaturdayLecturesSourceDay());
            assertEquals(6, cfg1.getDailyPeriods(Day.SATURDAY));
            assertFalse(cfg1.isRecessEnabled(Day.SATURDAY));

            // D. Sat lectures OFF, Sat recess ON (source WEDNESDAY: P3, 25m) -> 200 OK
            HttpResponse<String> satRecOnly = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":7,"WEDNESDAY":7,"THURSDAY":8,"FRIDAY":7,"SATURDAY":5},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":false,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":true},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":2,"WEDNESDAY":3,"THURSDAY":4,"FRIDAY":4,"SATURDAY":3},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":15,"WEDNESDAY":25,"THURSDAY":20,"FRIDAY":20,"SATURDAY":25},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": false,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": true,
                        "saturdayLecturesSourceDay": null,
                        "saturdayRecessSourceDay": "WEDNESDAY"
                      }
                    }
                    """);
            assertEquals(200, satRecOnly.statusCode(), satRecOnly.body());
            SchoolConfig cfg2 = SchoolConfig.load(cfgFile.getAbsolutePath());
            assertFalse(cfg2.isSyncSaturdayLectures());
            assertTrue(cfg2.isSyncSaturdayRecess());
            assertEquals(Day.WEDNESDAY, cfg2.getSaturdayRecessSourceDay());
            assertEquals(5, cfg2.getDailyPeriods(Day.SATURDAY));
            assertEquals(3, cfg2.getRecessAfterPeriod(Day.SATURDAY));
            assertEquals(25, cfg2.getRecessDuration(Day.SATURDAY));

            // E. Sat recess ON mismatch -> HTTP 400
            HttpResponse<String> satRecMismatch = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":7,"WEDNESDAY":7,"THURSDAY":8,"FRIDAY":7,"SATURDAY":5},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":false,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":true},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":2,"WEDNESDAY":3,"THURSDAY":4,"FRIDAY":4,"SATURDAY":2},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":15,"WEDNESDAY":25,"THURSDAY":20,"FRIDAY":20,"SATURDAY":25},
                        "syncWeekdayLectures": false,
                        "syncWeekdayRecess": false,
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": true,
                        "saturdayRecessSourceDay": "WEDNESDAY"
                      }
                    }
                    """);
            assertEquals(400, satRecMismatch.statusCode(), satRecMismatch.body());

            // F. Both Saturday syncs ON with both weekday syncs ON -> 200 OK
            HttpResponse<String> bothOn = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY"],
                        "dailyPeriods": {"MONDAY":8,"TUESDAY":8,"WEDNESDAY":8,"THURSDAY":8,"FRIDAY":8,"SATURDAY":8},
                        "dailyRecessEnabled": {"MONDAY":true,"TUESDAY":true,"WEDNESDAY":true,"THURSDAY":true,"FRIDAY":true,"SATURDAY":true},
                        "dailyRecessAfterPeriod": {"MONDAY":4,"TUESDAY":4,"WEDNESDAY":4,"THURSDAY":4,"FRIDAY":4,"SATURDAY":4},
                        "dailyRecessDurations": {"MONDAY":20,"TUESDAY":20,"WEDNESDAY":20,"THURSDAY":20,"FRIDAY":20,"SATURDAY":20},
                        "syncWeekdayLectures": true,
                        "syncWeekdayRecess": true,
                        "syncSaturdayLectures": true,
                        "syncSaturdayRecess": true
                      }
                    }
                    """);
            assertEquals(200, bothOn.statusCode(), bothOn.body());

            // G. Turning Saturday syncs OFF preserves current values (8 periods, recess P4, 20m)
            HttpResponse<String> turnedOff = postModel(client, server.getBaseUrl(), """
                    {
                      "bellSchedule": {
                        "syncSaturdayLectures": false,
                        "syncSaturdayRecess": false,
                        "saturdayLecturesSourceDay": null,
                        "saturdayRecessSourceDay": null
                      }
                    }
                    """);
            assertEquals(200, turnedOff.statusCode(), turnedOff.body());
            JsonNode jOff = MAPPER.readTree(turnedOff.body());
            assertFalse(jOff.get("model").get("bellSchedule").get("syncSaturdayLectures").asBoolean());
            assertFalse(jOff.get("model").get("bellSchedule").get("syncSaturdayRecess").asBoolean());
            assertEquals(8, jOff.get("model").get("bellSchedule").get("dailyPeriods").get("SATURDAY").asInt());
            assertTrue(jOff.get("model").get("bellSchedule").get("dailyRecessEnabled").get("SATURDAY").asBoolean());
            assertEquals(4, jOff.get("model").get("bellSchedule").get("dailyRecessAfterPeriod").get("SATURDAY").asInt());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testLegacyV141YamlMigrationPreservesDifferingWeekdays(@TempDir Path tempDir) throws Exception {
        // Legacy v1.4.1 YAML without schedule.sync block, with differing weekday counts and differing recess
        Path legacyYaml = tempDir.resolve("legacy-v141.yaml");
        String content = """
                school: {name: Legacy School, academic_year: 2026-27}
                schedule:
                  days: [MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY]
                  periods_per_day: 8
                  recess_after_period: 4
                  weekly_required_periods_per_class: 42
                  daily_periods: {MONDAY: 8, TUESDAY: 7, WEDNESDAY: 8, THURSDAY: 7, FRIDAY: 8, SATURDAY: 4}
                  daily_recess_enabled: {MONDAY: true, TUESDAY: true, WEDNESDAY: false, THURSDAY: true, FRIDAY: true, SATURDAY: false}
                  daily_recess_after_period: {MONDAY: 4, TUESDAY: 3, WEDNESDAY: 4, THURSDAY: 4, FRIDAY: 4, SATURDAY: 2}
                  daily_recess_durations: {MONDAY: 20, TUESDAY: 25, WEDNESDAY: 20, THURSDAY: 20, FRIDAY: 20, SATURDAY: 15}
                """;
        Files.writeString(legacyYaml, content, StandardCharsets.UTF_8);

        SchoolConfig migrated = SchoolConfig.load(legacyYaml.toString());
        assertFalse(migrated.isSyncWeekdayLectures(), "Differing weekday periods must infer syncWeekdayLectures=false");
        assertFalse(migrated.isSyncWeekdayRecess(), "Differing weekday recess must infer syncWeekdayRecess=false");
        assertFalse(migrated.isSyncSaturdayLectures(), "Missing Saturday lecture sync must default false");
        assertFalse(migrated.isSyncSaturdayRecess(), "Missing Saturday recess sync must default false");
        assertEquals(7, migrated.getDailyPeriods(Day.TUESDAY));
        assertEquals(8, migrated.getDailyPeriods(Day.MONDAY));
        assertFalse(migrated.isRecessEnabled(Day.WEDNESDAY));
        assertEquals(3, migrated.getRecessAfterPeriod(Day.TUESDAY));
        assertEquals(25, migrated.getRecessDuration(Day.TUESDAY));

        // Uniform legacy v1.4.1 YAML infers true for weekday syncs and false for Saturday syncs
        Path uniformYaml = tempDir.resolve("uniform-v141.yaml");
        String uniformContent = """
                school: {name: Uniform School, academic_year: 2026-27}
                schedule:
                  days: [MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY]
                  periods_per_day: 8
                  recess_after_period: 4
                  weekly_required_periods_per_class: 44
                  daily_periods: {MONDAY: 8, TUESDAY: 8, WEDNESDAY: 8, THURSDAY: 8, FRIDAY: 8, SATURDAY: 4}
                  daily_recess_enabled: {MONDAY: true, TUESDAY: true, WEDNESDAY: true, THURSDAY: true, FRIDAY: true, SATURDAY: false}
                  daily_recess_after_period: {MONDAY: 4, TUESDAY: 4, WEDNESDAY: 4, THURSDAY: 4, FRIDAY: 4, SATURDAY: 2}
                  daily_recess_durations: {MONDAY: 20, TUESDAY: 20, WEDNESDAY: 20, THURSDAY: 20, FRIDAY: 20, SATURDAY: 20}
                """;
        Files.writeString(uniformYaml, uniformContent, StandardCharsets.UTF_8);

        SchoolConfig migratedUniform = SchoolConfig.load(uniformYaml.toString());
        assertTrue(migratedUniform.isSyncWeekdayLectures());
        assertTrue(migratedUniform.isSyncWeekdayRecess());
        assertFalse(migratedUniform.isSyncSaturdayLectures());
        assertFalse(migratedUniform.isSyncSaturdayRecess());
    }

    @Test
    public void testStructuredViolationMetadataMatchesValidatorCount() {
        SchoolConfig cfg = SchoolConfig.createDefault();
        SchoolClass va = new SchoolClass(5, "A");
        SchoolClass vb = new SchoolClass(5, "B");
        Teacher t1 = new Teacher("THN", "Test Teacher", 4, 2, false);
        Subject maths = new Subject("MATHS", "MATHS", SubjectCategory.CORE_ACADEMIC, false, false);
        Subject pe = new Subject("P.E", "P.E", SubjectCategory.ACTIVITY, false, false);

        TeachingAllocation a1 = new TeachingAllocation(1, va, t1, maths, 2, 1);
        TeachingAllocation a2 = new TeachingAllocation(2, vb, t1, pe, 1, 1);

        List<ScheduleAssignment> assigns = List.of(
                new ScheduleAssignment(va, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), t1, maths, a1),
                new ScheduleAssignment(vb, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(1)), t1, pe, a2), // H4 clash + H6 PE P1
                new ScheduleAssignment(va, new TimeSlot(Day.MONDAY, cfg.getPeriods().get(2)), t1, maths, a1)  // S1 same day
        );
        Schedule sched = new Schedule(assigns);
        AllocationReconciler.ReconciliationResult rec = new AllocationReconciler.ReconciliationResult(
                List.of(va, vb),
                Map.of(va.getCanonicalName(), va, vb.getCanonicalName(), vb),
                List.of(t1),
                Map.of(t1.getCode(), t1),
                List.of(maths, pe),
                Map.of(maths.getNormalizedName(), maths, pe.getNormalizedName(), pe),
                List.of(a1, a2),
                Collections.emptyMap(),
                new ReconciliationReport()
        );

        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(sched, rec, cfg, List.of());
        ScheduleEditorService svc = new ScheduleEditorService();
        List<Map<String, Object>> enriched = svc.enrichValidationViolations(val, rec, cfg);

        assertEquals(val.violations().size(), enriched.size(), "Enriched violations must preserve exact validator count");

        Map<String, Object> h4 = enriched.stream()
                .filter(m -> "H4".equals(m.get("constraintId")))
                .findFirst().orElseThrow();
        assertEquals("General / Unassigned", h4.get("primaryClassGroup"), "Multi-class H4 clash must group under General / Unassigned");
        assertEquals(2, ((List<?>) h4.get("affectedClassLabels")).size());

        Map<String, Object> h6 = enriched.stream()
                .filter(m -> "H6".equals(m.get("constraintId")))
                .findFirst().orElseThrow();
        assertEquals(vb.getDisplayName(), h6.get("primaryClassGroup"));
        assertEquals("P.E", h6.get("primarySubjectGroup"));
        assertEquals(List.of("Monday"), h6.get("affectedDays"));
        assertEquals(List.of(1), h6.get("affectedPeriods"));

        Map<String, Object> s1 = enriched.stream()
                .filter(m -> "S1".equals(m.get("constraintId")))
                .findFirst().orElseThrow();
        assertEquals(va.getDisplayName(), s1.get("primaryClassGroup"));
        assertEquals("MATHS", s1.get("primarySubjectGroup"));
        assertEquals(List.of("Monday"), s1.get("affectedDays"));
        assertEquals(List.of(1, 2), s1.get("affectedPeriods"));
    }
}
