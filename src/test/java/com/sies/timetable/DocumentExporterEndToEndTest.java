package com.sies.timetable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.server.TimetableHttpServer;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.validator.ScheduleValidator;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end acceptance tests verifying all 5 document export actions:
 * 1. Master Excel (.xlsx)
 * 2. Class PDF
 * 3. Student CSV
 * 4. Teacher CSV
 * 5. Output Folder
 *
 * Verifies HTTP routing, MIME types, Content-Disposition headers,
 * actual timetable data payload integrity, flexible class resolution, and on-demand generation.
 */
public class DocumentExporterEndToEndTest {

    private static TimetableHttpServer server;
    private static HttpClient client;
    private static final ObjectMapper mapper = new ObjectMapper();

    private static File testOutputDir;
    private static File excelFile;
    private static File studentCsvFile;
    private static File teacherCsvFile;
    private static File pdfDir;
    private static TimetableService.GenerationResult genResult;

    @BeforeAll
    public static void setUp() throws Exception {
        server = new TimetableHttpServer(0);
        server.start();

        client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        // Construct realistic school timetable model
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 1); // 1 class: Standard 5 Division A (5-A / VA)
        for (Day d : Day.values()) model.setDailyPeriods(d, 8);
        model.setWeeklyRequiredPeriodsPerClass(48);

        Subject maths = new Subject("MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject english = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject science = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(maths);
        model.addSubject(english);
        model.addSubject(science);

        SchoolClass sc = model.getGeneratedClasses().get(0); // 5-A / VA
        ManualTimetableModel.ProfessorEntry prof1 = new ManualTimetableModel.ProfessorEntry("Dr. Ramanujan", "T01", false);
        prof1.setClassTeacherOf(sc);
        prof1.addAllocation(new ManualTimetableModel.AllocationEntry(maths, List.of(sc), 20));
        model.addProfessor(prof1);

        ManualTimetableModel.ProfessorEntry prof2 = new ManualTimetableModel.ProfessorEntry("Prof. Shakespeare", "T02", false);
        prof2.addAllocation(new ManualTimetableModel.AllocationEntry(english, List.of(sc), 16));
        model.addProfessor(prof2);

        ManualTimetableModel.ProfessorEntry prof3 = new ManualTimetableModel.ProfessorEntry("Dr. Newton", "T03", false);
        prof3.addAllocation(new ManualTimetableModel.AllocationEntry(science, List.of(sc), 12));
        model.addProfessor(prof3);

        SchoolConfig config = model.getStructureConfig();
        testOutputDir = new File("target/test-output-exporters-" + System.currentTimeMillis());
        testOutputDir.mkdirs();
        config.setOutputDir(testOutputDir.getAbsolutePath());

        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult(config);

        List<ScheduleAssignment> assignments = new ArrayList<>();
        TeachingAllocation allocMath = recResult.allocations().stream().filter(a -> a.getSubject().equals(maths)).findFirst().orElseThrow();
        TeachingAllocation allocEng = recResult.allocations().stream().filter(a -> a.getSubject().equals(english)).findFirst().orElseThrow();
        TeachingAllocation allocSci = recResult.allocations().stream().filter(a -> a.getSubject().equals(science)).findFirst().orElseThrow();

        TeachingAllocation[] pool = new TeachingAllocation[]{allocMath, allocEng, allocSci};
        int idx = 0;
        for (Day d : config.getDays()) {
            for (int p = 1; p <= 8; p++) {
                Period period = config.getPeriods().get(p);
                TimeSlot slot = new TimeSlot(d, period);
                TeachingAllocation chosen = pool[idx % pool.length];
                assignments.add(new ScheduleAssignment(sc, slot, chosen.getTeacher(), chosen.getSubject(), chosen));
                idx++;
            }
        }

        Schedule schedule = new Schedule(assignments);
        ScheduleValidator.ScheduleValidationResult valResult =
                ScheduleValidator.validate(schedule, recResult, config, Collections.emptyList());

        excelFile = new File(testOutputDir, "timetable.xlsx");
        studentCsvFile = new File(testOutputDir, "student_timetable.csv");
        teacherCsvFile = new File(testOutputDir, "teacher_timetable.csv");
        pdfDir = new File(testOutputDir, "pdf");

        TimetableService.exportAll(schedule, recResult, valResult, config);

        genResult = new TimetableService.GenerationResult(
                true, null, schedule, recResult, valResult, config,
                testOutputDir, excelFile, studentCsvFile, teacherCsvFile, pdfDir, 1.25
        );

        server.setLatestResultForTesting(genResult);
    }

    @AfterAll
    public static void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (testOutputDir != null && testOutputDir.exists()) {
            deleteRecursively(testOutputDir);
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        file.delete();
    }

    // =========================================================================
    // 1. Master Excel (.xlsx) Verification
    // =========================================================================

    @Test
    public void testMasterExcelExport() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=excel"))
                .GET()
                .build();

        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());

        // Header checks
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                response.headers().firstValue("Content-Type").orElse(""));
        String disp = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disp.contains("SIES_Master_Timetable.xlsx") || disp.contains("timetable.xlsx"),
                "Content-Disposition must contain Excel filename: " + disp);

        // CORS Exposure check
        String expose = response.headers().firstValue("Access-Control-Expose-Headers").orElse("");
        assertTrue(expose.contains("Content-Disposition"), "CORS must expose Content-Disposition header");

        // Content verification: Parse real Excel workbook
        byte[] bytes = response.body();
        assertTrue(bytes.length > 1000, "Excel export must be non-empty and well-sized");
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertTrue(wb.getNumberOfSheets() > 0, "Workbook must contain sheets");
            assertNotNull(wb.getSheetAt(0), "First sheet must exist");
        }
    }

    // =========================================================================
    // 2. Class PDF Verification
    // =========================================================================

    @Test
    public void testClassPdfExportByStandardDivision() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=pdf&class=5-A"))
                .GET()
                .build();

        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());

        assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElse(""));
        String disp = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disp.contains("5-A"), "Content-Disposition must reference class 5-A: " + disp);

        byte[] bytes = response.body();
        assertTrue(bytes.length > 500, "PDF export must contain valid byte stream");
        // Check PDF magic bytes "%PDF"
        String magic = new String(bytes, 0, Math.min(bytes.length, 5), StandardCharsets.US_ASCII);
        assertTrue(magic.startsWith("%PDF"), "Response must begin with %PDF header");
    }

    @Test
    public void testClassPdfExportByCanonicalRomanNumeral() throws Exception {
        // Requesting with Roman numeral 'VA' must map to class 5-A
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=pdf&class=VA"))
                .GET()
                .build();

        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());

        assertEquals("application/pdf", response.headers().firstValue("Content-Type").orElse(""));
        String disp = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disp.contains("5-A") || disp.contains("VA"), "Content-Disposition must reference requested class: " + disp);

        byte[] bytes = response.body();
        String magic = new String(bytes, 0, Math.min(bytes.length, 5), StandardCharsets.US_ASCII);
        assertTrue(magic.startsWith("%PDF"), "Response must begin with %PDF header");
    }

    @Test
    public void testClassPdfExportInvalidClassReturns404() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=pdf&class=NONEXISTENT_99Z"))
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, response.statusCode());

        JsonNode json = mapper.readTree(response.body());
        assertEquals("NOT_FOUND", json.get("status").asText());
        assertTrue(json.get("error").asText().contains("NONEXISTENT_99Z"),
                "Error message must clearly identify the requested invalid class");
    }

    // =========================================================================
    // 3. Student CSV Verification
    // =========================================================================

    @Test
    public void testStudentCsvExport() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=student_csv"))
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode());

        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/csv"));
        String disp = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disp.contains("student_timetable.csv"));

        String body = response.body();
        assertTrue(body.contains("Standard,Division,Class,Day"), "CSV must include student schedule header");
        assertTrue(body.contains("MATHEMATICS") || body.contains("ENGLISH"), "CSV must contain actual scheduled subjects");
    }

    // =========================================================================
    // 4. Teacher CSV Verification
    // =========================================================================

    @Test
    public void testTeacherCsvExport() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=teacher_csv"))
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode());

        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/csv"));
        String disp = response.headers().firstValue("Content-Disposition").orElse("");
        assertTrue(disp.contains("teacher_timetable.csv"));

        String body = response.body();
        assertTrue(body.contains("TeacherCode,TeacherName,TotalWorkload,Day"), "CSV must include teacher schedule header");
        assertTrue(body.contains("T01") || body.contains("T02"), "CSV must contain actual teacher codes");
    }

    // =========================================================================
    // 5. Output Folder Verification
    // =========================================================================

    @Test
    public void testOpenOutputFolderEndpoint() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/open-folder"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());

        JsonNode json = mapper.readTree(response.body());
        assertEquals("SUCCESS", json.get("status").asText());
        assertTrue(json.has("opened"));
        assertTrue(json.has("path"));
        File returnedDir = new File(json.get("path").asText());
        assertTrue(returnedDir.exists(), "Returned output path must exist on the local filesystem");
    }

    // =========================================================================
    // 6. Resilience: On-Demand Regeneration If Disk Files Deleted
    // =========================================================================

    @Test
    public void testOnDemandRegenerationWhenFileDeleted() throws Exception {
        // Delete the Excel file on disk to simulate missing file
        if (excelFile.exists()) {
            assertTrue(excelFile.delete(), "Excel file should be deletable for resilience test");
        }
        assertFalse(excelFile.exists());

        // Calling export must automatically regenerate the file on the fly
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(server.getBaseUrl() + "/api/export/download?type=excel"))
                .GET()
                .build();

        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        assertTrue(response.body().length > 1000);
        assertTrue(excelFile.exists(), "File should be regenerated on disk on demand");
    }
}
