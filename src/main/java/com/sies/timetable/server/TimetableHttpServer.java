package com.sies.timetable.server;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.service.ScheduleAnalyticsService;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.SolverDiagnosticsService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.ScheduleValidator;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import com.sies.timetable.exporter.ExcelTimetableExporter;
import com.sies.timetable.exporter.PdfTimetableExporter;
import com.sies.timetable.exporter.StudentTimetableCsvExporter;
import com.sies.timetable.exporter.TeacherTimetableCsvExporter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Lightweight HTTP API Server binding strictly to loopback (127.0.0.1).
 * Serves frontend clients (Vite / Tauri) with zero bloat using Java 21 Virtual Threads.
 * Features asynchronous CP-SAT solver execution, progress streaming, grid inspection, and export downloads.
 */
public class TimetableHttpServer {

    private static final Logger LOGGER = Logger.getLogger(TimetableHttpServer.class.getName());
    private static final String HOST = "127.0.0.1";

    public record SolverJobStatus(
            String status, // IDLE, RUNNING, COMPLETED, FAILED, CANCELLED
            String jobId,
            int step,
            int totalSteps,
            int percent,
            String message,
            double elapsedSeconds,
            boolean isSuccess,
            String error,
            String outcomeClassification,
            boolean hasDiagnostics
    ) {
        public SolverJobStatus(String status, String jobId, int step, int totalSteps, int percent,
                               String message, double elapsedSeconds, boolean isSuccess, String error) {
            this(status, jobId, step, totalSteps, percent, message, elapsedSeconds, isSuccess, error, null, false);
        }
    }

    private final int requestedPort;
    private HttpServer server;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final CountDownLatch stopLatch = new CountDownLatch(1);

    // Asynchronous Solver & Studio State
    private final AtomicReference<SolverJobStatus> currentJob = new AtomicReference<>(
            new SolverJobStatus("IDLE", null, 0, 7, 0, "Ready to generate", 0.0, false, null)
    );
    private final ScheduleEditorService editorService = new ScheduleEditorService();
    private volatile Thread runningSolverThread = null;
    private final ManualTimetableModel activeModel = new ManualTimetableModel();
    private File activeConfigFile = new File("config/school-config.yaml");

    public TimetableHttpServer(int port) {
        this.requestedPort = port;
        this.objectMapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL)
                .enable(SerializationFeature.INDENT_OUTPUT);
        this.activeModel.loadDefaultSchoolPreset();
    }

    public ScheduleEditorService getEditorService() {
        return editorService;
    }

    public void setConfigFile(File file) {
        this.activeConfigFile = file;
    }

    public File getConfigFile() {
        return this.activeConfigFile;
    }

    public ManualTimetableModel getActiveModel() {
        return activeModel;
    }

    public void setLatestResultForTesting(TimetableService.GenerationResult result) {
        editorService.setLatestResultForTesting(result);
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            LOGGER.warning("Server is already running on port " + getPort());
            return;
        }

        server = HttpServer.create(new InetSocketAddress(HOST, requestedPort), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());

        registerRoutes();

        server.start();
        LOGGER.info("Timetable HTTP API Server started at http://" + HOST + ":" + getPort());
    }

    public synchronized void stop(int delaySeconds) {
        if (server != null) {
            LOGGER.info("Stopping Timetable HTTP API Server...");
            server.stop(delaySeconds);
            server = null;
            editorService.shutdown();
            scheduler.shutdown();
            stopLatch.countDown();
        }
    }

    public void awaitTermination() throws InterruptedException {
        stopLatch.await();
    }

    public int getPort() {
        if (server != null) {
            return server.getAddress().getPort();
        }
        return requestedPort;
    }

    public String getBaseUrl() {
        return "http://" + HOST + ":" + getPort();
    }

    public void setLatestResult(TimetableService.GenerationResult result) {
        editorService.setLatestResult(result);
    }

    public TimetableService.GenerationResult getLatestResult() {
        return editorService.getLatestResult();
    }

    private void registerRoutes() {
        // Phase 1 Core API Endpoints
        server.createContext("/api/health", new HealthHandler());
        server.createContext("/api/config", new ConfigHandler());
        server.createContext("/api/workspace/detect", new WorkspaceDetectHandler());
        server.createContext("/api/model/preset", new ModelPresetHandler());
        server.createContext("/api/model/validate", new ModelValidateHandler());
        server.createContext("/api/admin/shutdown", new ShutdownHandler());

        // Phase 3 Solver & Timetable Studio Endpoints
        server.createContext("/api/solve/start", new SolveStartHandler());
        server.createContext("/api/solve/status", new SolveStatusHandler());
        server.createContext("/api/solve/cancel", new SolveCancelHandler());
        server.createContext("/api/solve/diagnostics", new SolveDiagnosticsHandler());
        server.createContext("/api/schedule/summary", new ScheduleSummaryHandler());
        server.createContext("/api/schedule/class", new ScheduleClassHandler());
        server.createContext("/api/schedule/teacher", new ScheduleTeacherHandler());
        server.createContext("/api/schedule/validation", new ScheduleValidationHandler());
        server.createContext("/api/analytics/summary", new AnalyticsSummaryHandler());
        server.createContext("/api/analytics/classes", new AnalyticsClassesHandler());
        server.createContext("/api/analytics/teachers", new AnalyticsTeachersHandler());
        server.createContext("/api/analytics/subjects", new AnalyticsSubjectsHandler());
        server.createContext("/api/analytics/workload", new AnalyticsWorkloadHandler());
        server.createContext("/api/export/download", new ExportDownloadHandler());
        server.createContext("/api/export/open-folder", new ExportOpenFolderHandler());
        server.createContext("/api/export/sync", new ExportSyncHandler());
        server.createContext("/api/export/status", new ExportStatusHandler());

        // School Setup & Inputs Workspace Endpoints (Batch 1)
        server.createContext("/api/setup/model", new SetupModelHandler());
        server.createContext("/api/setup/reset", new SetupResetHandler());
        server.createContext("/api/setup/validate", new SetupValidateHandler());
        server.createContext("/api/constraints", new ConstraintsHandler());

        // Smart Timetable Editing Endpoints
        server.createContext("/api/schedule/edit/validate", new ScheduleEditValidateHandler());
        server.createContext("/api/schedule/edit/apply", new ScheduleEditApplyHandler());
        server.createContext("/api/schedule/edit/undo", new ScheduleEditUndoHandler());
        server.createContext("/api/schedule/edit/redo", new ScheduleEditRedoHandler());
        server.createContext("/api/schedule/edit/destinations", new ScheduleEditDestinationsHandler());
        server.createContext("/api/schedule/edit/suggestions", new ScheduleEditSuggestionsHandler());

        // Assignment Protection & Adaptive Conflict Repair Endpoints
        server.createContext("/api/schedule/protections", new ScheduleProtectionsHandler());
        server.createContext("/api/schedule/repair/preview", new ScheduleRepairPreviewHandler());
        server.createContext("/api/schedule/repair/cancel", new ScheduleRepairCancelHandler());
        server.createContext("/api/schedule/repair/apply", new ScheduleRepairApplyHandler());
        server.createContext("/api/schedule/repair/reject", new ScheduleRepairRejectHandler());
    }

    // =========================================================================
    // Core Request Handlers (Phase 1)
    // =========================================================================

    private class HealthHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            try {
                Runtime runtime = Runtime.getRuntime();
                Map<String, Object> jvmStats = new LinkedHashMap<>();
                jvmStats.put("version", System.getProperty("java.version"));
                jvmStats.put("vendor", System.getProperty("java.vendor"));
                jvmStats.put("pid", ProcessHandle.current().pid());
                jvmStats.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
                jvmStats.put("availableProcessors", runtime.availableProcessors());
                jvmStats.put("totalMemoryBytes", runtime.totalMemory());
                jvmStats.put("freeMemoryBytes", runtime.freeMemory());
                jvmStats.put("maxMemoryBytes", runtime.maxMemory());

                Map<String, Object> solverInfo = new LinkedHashMap<>();
                solverInfo.put("engine", "Google OR-Tools CP-SAT");
                String ortoolsVer = com.google.ortools.sat.CpSolver.class.getPackage() != null
                        && com.google.ortools.sat.CpSolver.class.getPackage().getImplementationVersion() != null
                        ? com.google.ortools.sat.CpSolver.class.getPackage().getImplementationVersion()
                        : "9.11.4210";
                solverInfo.put("version", ortoolsVer);
                solverInfo.put("status", "AVAILABLE");
                solverInfo.put("authoritative", true);

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "UP");
                response.put("service", "SIES APJ School Timetable Generator Engine");
                response.put("apiVersion", "1.4.5");
                response.put("port", getPort());
                response.put("timestamp", System.currentTimeMillis());
                response.put("jvm", jvmStats);
                response.put("solver", solverInfo);

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/health", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ConfigHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            try {
                String query = exchange.getRequestURI().getQuery();
                String path = "config/school-config.yaml";
                if (query != null && query.startsWith("path=")) {
                    path = query.substring(5).trim();
                }

                File configFile = new File(path);
                SchoolConfig config;
                boolean loadedFromFile = false;
                if (configFile.exists() && configFile.isFile()) {
                    config = SchoolConfig.load(configFile.getAbsolutePath());
                    loadedFromFile = true;
                } else {
                    config = SchoolConfig.createDefault();
                }

                // Synchronize active parameters if querying default path
                if ("config/school-config.yaml".equalsIgnoreCase(path)) {
                    SchoolConfig activeCfg = activeModel.getStructureConfig();
                    config.setPeriodsPerDay(activeCfg.getPeriodsPerDay());
                    config.setDailyPeriods(activeCfg.getDailyPeriods());
                    config.setRecessAfterPeriod(activeCfg.getRecessAfterPeriod());
                    config.setWeeklyRequiredPeriodsPerClass(activeCfg.getWeeklyRequiredPeriodsPerClass());
                }

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("configPath", path);
                response.put("loadedFromFile", loadedFromFile);
                response.put("schoolName", config.getSchoolName());
                response.put("academicYear", config.getAcademicYear());
                response.put("days", config.getDays());
                response.put("periodsPerDay", config.getPeriodsPerDay());
                response.put("recessAfterPeriod", config.getRecessAfterPeriod());
                response.put("weeklyRequiredPeriodsPerClass", config.getWeeklyRequiredPeriodsPerClass());
                response.put("dailyPeriods", config.getDailyPeriods());
                response.put("coreAcademicSubjects", config.getCoreAcademicSubjects());
                response.put("activitySubjects", config.getActivitySubjects());
                response.put("specialCurricularSubjects", config.getSpecialCurricularSubjects());
                response.put("labResources", config.getLabResources());
                response.put("outputDir", config.getOutputDir());

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/config", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class WorkspaceDetectHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod()) && !"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET, POST");
                return;
            }

            try {
                String targetPath = ".";
                if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    String body = readBody(exchange);
                    if (!body.isBlank()) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> req = objectMapper.readValue(body, Map.class);
                        if (req.containsKey("path") && req.get("path") != null) {
                            targetPath = req.get("path").toString().trim();
                        }
                    }
                }

                File folder = new File(targetPath);
                TimetableService.FolderDetectionResult result = TimetableService.detectInputFiles(folder);

                Map<String, Object> details = new LinkedHashMap<>();
                details.put("isValid", result.isValid());
                details.put("folder", result.folder() != null ? result.folder().getAbsolutePath() : null);
                details.put("standardwiseFile", result.standardwiseFile() != null ? result.standardwiseFile().getAbsolutePath() : null);
                details.put("teacherwiseFile", result.teacherwiseFile() != null ? result.teacherwiseFile().getAbsolutePath() : null);
                details.put("classTeachersFile", result.classTeachersFile() != null ? result.classTeachersFile().getAbsolutePath() : null);
                details.put("constraintsFile", result.constraintsFile() != null ? result.constraintsFile().getAbsolutePath() : null);
                details.put("statusMessage", result.statusMessage());
                details.put("missingFiles", result.missingFiles());

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("detection", details);

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/workspace/detect", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ModelPresetHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            try {
                ManualTimetableModel model = new ManualTimetableModel();
                boolean loaded = model.loadDefaultSchoolPreset();

                Map<String, Object> preset = new LinkedHashMap<>();
                preset.put("loaded", loaded);
                preset.put("name", "SIES APJ School Standard 2026-27");
                preset.put("startStandard", model.getStartStandard());
                preset.put("endStandard", model.getEndStandard());

                List<Integer> standardsList = new ArrayList<>(model.getStandardDivisionsCount().keySet());
                preset.put("standards", standardsList);

                Map<Integer, Integer> divisions = new LinkedHashMap<>();
                for (int s : standardsList) {
                    divisions.put(s, model.getDivisionsCount(s));
                }
                preset.put("divisions", divisions);
                preset.put("totalClasses", model.getGeneratedClasses().size());
                preset.put("totalSubjects", model.getSubjects().size());
                preset.put("totalProfessors", model.getProfessors().size());
                preset.put("weeklyRequiredPeriodsPerClass", model.getWeeklyRequiredPeriodsPerClass());
                preset.put("recessAfterPeriod", model.getRecessAfterPeriod());

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("preset", preset);

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/model/preset", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ModelValidateHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String targetPath = ".";
                String body = readBody(exchange);
                if (!body.isBlank()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> req = objectMapper.readValue(body, Map.class);
                    if (req.containsKey("folder") && req.get("folder") != null) {
                        targetPath = req.get("folder").toString().trim();
                    }
                }

                File folder = new File(targetPath);
                TimetableService.FolderDetectionResult detection = TimetableService.detectInputFiles(folder);

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("isValid", detection.isValid());
                response.put("statusMessage", detection.statusMessage());
                response.put("missingFiles", detection.missingFiles());

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/model/validate", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ShutdownHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress()) {
                Map<String, Object> forbidden = Map.of(
                        "status", "FORBIDDEN",
                        "error", "Shutdown endpoint is restricted strictly to loopback callers."
                );
                sendJsonResponse(exchange, 403, forbidden);
                return;
            }

            Map<String, Object> response = Map.of(
                    "status", "SHUTTING_DOWN",
                    "message", "Timetable HTTP API Server is terminating gracefully."
            );
            sendJsonResponse(exchange, 200, response);

            scheduler.schedule(() -> {
                LOGGER.info("Shutdown initiated by administrative API request.");
                stop(0);
            }, 300, TimeUnit.MILLISECONDS);
        }
    }

    // =========================================================================
    // Phase 3 Solver & Studio Request Handlers
    // =========================================================================

    private class SolveStartHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            SolverJobStatus activeJob = currentJob.get();
            if ("RUNNING".equalsIgnoreCase(activeJob.status()) || editorService.isGenerationInProgress()) {
                sendJsonResponse(exchange, 409, Map.of(
                        "status", "BUSY",
                        "message", "A timetable solver job is already actively running."
                ));
                return;
            }

            String mode = "preset";
            String folderPath = ".";
            String body = readBody(exchange);
            if (!body.isBlank()) {
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> req = objectMapper.readValue(body, Map.class);
                    if (req.containsKey("mode") && req.get("mode") != null) {
                        mode = req.get("mode").toString().trim();
                    }
                    if (req.containsKey("folder") && req.get("folder") != null) {
                        folderPath = req.get("folder").toString().trim();
                    }
                } catch (Exception ignored) {}
            }

            final String finalMode = mode;
            final String finalFolderPath = folderPath;
            final String jobId = "job-" + System.currentTimeMillis();
            final long startTime = System.currentTimeMillis();

            editorService.setGenerationInProgress(true);
            currentJob.set(new SolverJobStatus(
                    "RUNNING", jobId, 1, 7, 14,
                    "Loading configuration and constraint specifications...",
                    0.0, false, null, null, false
            ));

            runningSolverThread = Thread.ofVirtual().name("solver-" + jobId).start(() -> {
                try {
                    TimetableService.ProgressListener listener = (step, total, msg) -> {
                        if ("CANCELLED".equalsIgnoreCase(currentJob.get().status())) return;
                        double elapsed = (System.currentTimeMillis() - startTime) / 1000.0;
                        int pct = (step * 100) / total;
                        currentJob.set(new SolverJobStatus("RUNNING", jobId, step, total, pct, msg, elapsed, false, null, null, false));
                    };

                    TimetableService.GenerationResult result;
                    if ("workspace".equalsIgnoreCase(finalMode)) {
                        File folder = new File(finalFolderPath);
                        TimetableService.FolderDetectionResult detection = TimetableService.detectInputFiles(folder);
                        if (!detection.isValid()) {
                            double elapsed = (System.currentTimeMillis() - startTime) / 1000.0;
                            String missingMsg = "Missing required files: " + String.join(", ", detection.missingFiles());
                            SolverDiagnosticsService.SolverDiagnosticsReport diag = SolverDiagnosticsService.buildFailureDiagnostics(
                                    missingMsg, "INVALID_INPUT", null, null, null, null, elapsed
                            );
                            editorService.setLatestDiagnostics(diag);
                            currentJob.set(new SolverJobStatus(
                                    "FAILED", jobId, 1, 7, 0,
                                    missingMsg,
                                    elapsed, false, "Input files missing", "INVALID_INPUT", true
                            ));
                            return;
                        }
                        SchoolConfig wsConfig;
                        synchronized (activeModel) {
                            try {
                                String cfgPath = (activeConfigFile != null && activeConfigFile.exists())
                                        ? activeConfigFile.getAbsolutePath()
                                        : "config/school-config.yaml";
                                wsConfig = SchoolConfig.load(cfgPath);
                            } catch (Exception ignored) {
                                wsConfig = activeModel.buildSchoolConfig();
                            }
                            // Overlay current in-memory constraint settings so workspace solves honor UI/API rule changes
                            SchoolConfig activeCfg = activeModel.buildSchoolConfig();
                            for (int h = 1; h <= 13; h++) {
                                String hid = "H" + h;
                                wsConfig.setHardConstraintEnabled(hid, activeCfg.isHardConstraintEnabled(hid));
                            }
                            wsConfig.setSynchronizedActivities(activeCfg.getSynchronizedActivities());
                            wsConfig.setH2MaxContinuousLectures(activeCfg.getH2MaxContinuousLectures());
                            wsConfig.setH5MaxConcurrentLabClasses(activeCfg.getH5MaxConcurrentLabClasses());
                            wsConfig.setH6ProhibitedPeriod(activeCfg.getH6ProhibitedPeriod());
                            wsConfig.setH8MaxActivityPeriodsPerDay(activeCfg.getH8MaxActivityPeriodsPerDay());
                            for (int s = 1; s <= 9; s++) {
                                String sid = "S" + s;
                                wsConfig.setSoftConstraintEnabled(sid, activeCfg.isSoftConstraintEnabled(sid));
                                wsConfig.setSoftConstraintWeight(sid, activeCfg.getWeight(sid, 0));
                            }
                            wsConfig.setS7ConsecutiveMode(activeCfg.getS7ConsecutiveMode());
                            wsConfig.setS8AvoidConsecutiveLanguages(activeCfg.isS8AvoidConsecutiveLanguages());
                            wsConfig.setS8MaxLanguagesPerDaySoft(activeCfg.getS8MaxLanguagesPerDaySoft());
                            wsConfig.setLinguisticSubjects(activeCfg.getLinguisticSubjects());
                        }
                        result = TimetableService.generate(detection, wsConfig, listener);
                    } else {
                        // Solve authoritative active configured model (preserves manual setup edits)
                        result = TimetableService.generate(activeModel, listener);
                    }

                    double finalElapsed = (System.currentTimeMillis() - startTime) / 1000.0;
                    boolean userCancelled = "CANCELLED".equalsIgnoreCase(currentJob.get().status())
                            || (result.diagnosticsReport() != null && "CANCELLED".equalsIgnoreCase(result.diagnosticsReport().outcomeClassification()));

                    if (result.isSuccess() && !userCancelled) {
                        editorService.commitGeneratedResult(result);
                        String outcomeCls = result.telemetry() != null ? result.telemetry().outcomeClassification() : "FEASIBLE";
                        currentJob.set(new SolverJobStatus(
                                "COMPLETED", jobId, 7, 7, 100,
                                "Timetable generation complete with 0 hard constraint violations!",
                                finalElapsed, true, null, outcomeCls, result.diagnosticsReport() != null
                        ));
                    } else if (userCancelled) {
                        SolverDiagnosticsService.SolverDiagnosticsReport cancelDiag = result.diagnosticsReport() != null
                                && "CANCELLED".equalsIgnoreCase(result.diagnosticsReport().outcomeClassification())
                                ? result.diagnosticsReport()
                                : SolverDiagnosticsService.buildFailureDiagnostics(
                                        "Solver interrupted by user cancellation.", "CANCELLED",
                                        result.telemetry(), result.reconciliationResult(), result.config(), result.inputChecks(), finalElapsed
                                );
                        editorService.setLatestDiagnostics(cancelDiag);
                        SolverJobStatus prev = currentJob.get();
                        currentJob.set(new SolverJobStatus(
                                "CANCELLED", jobId, prev.step(), 7, prev.percent(),
                                "Solver interrupted by user cancellation.",
                                finalElapsed, false, "User cancelled", "CANCELLED", true
                        ));
                    } else {
                        SolverDiagnosticsService.SolverDiagnosticsReport diag = result.diagnosticsReport();
                        if (diag == null) {
                            diag = SolverDiagnosticsService.buildFailureDiagnostics(
                                    result.errorMessage(), "UNKNOWN", result.telemetry(),
                                    result.reconciliationResult(), result.config(), result.inputChecks(), finalElapsed
                            );
                        }
                        editorService.setLatestDiagnostics(diag);
                        String outcomeCls = diag.outcomeClassification();
                        currentJob.set(new SolverJobStatus(
                                "FAILED", jobId, 7, 7, 100,
                                result.errorMessage(), finalElapsed, false, result.errorMessage(), outcomeCls, true
                        ));
                    }
                } catch (Exception e) {
                    double finalElapsed = (System.currentTimeMillis() - startTime) / 1000.0;
                    boolean userCancelled = "CANCELLED".equalsIgnoreCase(currentJob.get().status());
                    String cls = userCancelled ? "CANCELLED" : "UNKNOWN";
                    SolverDiagnosticsService.SolverDiagnosticsReport diag = SolverDiagnosticsService.buildFailureDiagnostics(
                            e.getMessage(), cls, null, null, null, null, finalElapsed
                    );
                    editorService.setLatestDiagnostics(diag);
                    currentJob.set(new SolverJobStatus(
                            userCancelled ? "CANCELLED" : "FAILED", jobId, 7, 7, 100,
                            userCancelled ? "Solver interrupted by user cancellation." : diag.summaryExplanation(),
                            finalElapsed, false, diag.summaryExplanation(), cls, true
                    ));
                } finally {
                    editorService.setGenerationInProgress(false);
                    runningSolverThread = null;
                }
            });

            sendJsonResponse(exchange, 202, Map.of(
                    "status", "ACCEPTED",
                    "jobId", jobId,
                    "message", "Timetable generation started asynchronously."
            ));
        }
    }

    private class SolveStatusHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            sendJsonResponse(exchange, 200, currentJob.get());
        }
    }

    private class SolveCancelHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            if (runningSolverThread != null) {
                runningSolverThread.interrupt();
                CpSatTimetableSolver.cancelActiveSolve();
                SolverJobStatus job = currentJob.get();
                SolverDiagnosticsService.SolverDiagnosticsReport cancelDiag =
                        SolverDiagnosticsService.buildFailureDiagnostics(
                                "Solver interrupted by user cancellation.",
                                "CANCELLED",
                                null, null, null, null,
                                job.elapsedSeconds()
                        );
                editorService.setLatestDiagnostics(cancelDiag);
                currentJob.set(new SolverJobStatus(
                        "CANCELLED", job.jobId(), job.step(), 7, job.percent(),
                        "Solver interrupted by user cancellation.", job.elapsedSeconds(), false, "User cancelled",
                        "CANCELLED", true
                ));
                sendJsonResponse(exchange, 200, Map.of("status", "CANCELLED", "message", "Solver cancellation requested."));
            } else {
                sendJsonResponse(exchange, 200, Map.of("status", "IDLE", "message", "No active solver job running."));
            }
        }
    }

    private class SolveDiagnosticsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            try {
                SolverJobStatus job = currentJob.get();
                SolverDiagnosticsService.SolverDiagnosticsReport diagnostics = editorService.getLatestDiagnostics();
                if (diagnostics == null && editorService.getLatestResult() != null) {
                    diagnostics = editorService.getLatestResult().diagnosticsReport();
                }

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", diagnostics != null);
                response.put("jobStatus", job != null ? job.status() : "IDLE");
                response.put("outcomeClassification", diagnostics != null ? diagnostics.outcomeClassification() : (job != null ? job.outcomeClassification() : null));
                response.put("diagnostics", diagnostics);

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/solve/diagnostics", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleSummaryHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            try {
                TimetableService.GenerationResult latest = editorService.getLatestResult();
                boolean stale = editorService.isScheduleStale();
                if (latest == null || !latest.isSuccess()) {
                    Map<String, Object> resp = new LinkedHashMap<>();
                    resp.put("status", "SUCCESS");
                    resp.put("available", false);
                    resp.put("isStale", stale);
                    resp.put("message", "No generated timetable is currently available in memory. Trigger generation first.");
                    sendJsonResponse(exchange, 200, resp);
                    return;
                }

                List<String> classes = (latest.reconciliationResult() != null && latest.reconciliationResult().classes() != null)
                        ? latest.reconciliationResult().classes().stream().map(SchoolClass::getCanonicalName).toList()
                        : List.of();

                List<Map<String, Object>> teachers = (latest.reconciliationResult() != null && latest.reconciliationResult().teachers() != null)
                        ? latest.reconciliationResult().teachers().stream().map(t -> {
                            Map<String, Object> map = new LinkedHashMap<>();
                            map.put("code", t.getCode());
                            map.put("name", t.getFullName());
                            map.put("totalWorkload", t.getTotalWorkload());
                            map.put("isFreeTeacher", t.isFreeTeacher());
                            return map;
                        }).toList()
                        : List.of();

                ScheduleEditorService.ExportStatus exportStatus = editorService.getExportStatus();
                Map<String, Integer> dailyPeriodsMap = new LinkedHashMap<>();
                Map<String, Map<Integer, String>> dayPeriodTimingsMap = new LinkedHashMap<>();
                Map<String, String> dayRecessTimingsMap = new LinkedHashMap<>();
                if (latest.config() != null) {
                    for (Day d : latest.config().getDays()) {
                        dailyPeriodsMap.put(d.name(), latest.config().getDailyPeriods(d));
                        dayPeriodTimingsMap.put(d.name(), latest.config().computePeriodTimings(d));
                        dayRecessTimingsMap.put(d.name(), latest.config().getRecessTiming(d));
                    }
                }

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("isStale", stale);
                response.put("revision", editorService.getCurrentRevision());
                response.put("exportsSynced", exportStatus.exportsSynced());
                response.put("exportSyncing", exportStatus.syncing());
                response.put("history", editorService.getHistoryStatus());
                response.put("protectionCounts", editorService.getProtectionCounts());
                response.put("dailyPeriods", dailyPeriodsMap);
                response.put("dayPeriodTimings", dayPeriodTimingsMap);
                response.put("dayRecessTimings", dayRecessTimingsMap);
                response.put("solveTimeSeconds", latest.solveTimeSeconds());
                response.put("outcomeClassification", latest.telemetry() != null ? latest.telemetry().outcomeClassification() : null);
                response.put("telemetry", latest.telemetry());
                response.put("allHardConstraintsPassed", latest.validationResult() != null && latest.validationResult().allHardConstraintsPassed());
                response.put("totalHardViolations", latest.validationResult() != null ? latest.validationResult().totalHardViolations() : 0);
                response.put("totalSoftPenalty", latest.validationResult() != null ? latest.validationResult().totalSoftPenalty() : 0);
                response.put("totalClasses", classes.size());
                response.put("classes", classes);
                response.put("totalTeachers", teachers.size());
                response.put("teachers", teachers);
                Map<String, Object> outputFiles = new LinkedHashMap<>();
                outputFiles.put("excelPath", latest.excelFile() != null ? latest.excelFile().getPath() : null);
                outputFiles.put("studentCsvPath", latest.studentCsvFile() != null ? latest.studentCsvFile().getPath() : null);
                outputFiles.put("teacherCsvPath", latest.teacherCsvFile() != null ? latest.teacherCsvFile().getPath() : null);
                outputFiles.put("pdfDir", latest.pdfDir() != null ? latest.pdfDir().getPath() : null);
                response.put("outputFiles", outputFiles);

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/summary", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleClassHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            if (latest == null || !latest.isSuccess()) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "No generated timetable is available. Please run generation first."
                ));
                return;
            }

            String query = exchange.getRequestURI().getQuery();
            String classId = "5-A";
            if (query != null && query.contains("id=")) {
                for (String part : query.split("&")) {
                    if (part.startsWith("id=")) {
                        classId = part.substring(3).trim();
                        break;
                    }
                }
            }

            SchoolClass targetClass = null;
            for (SchoolClass c : latest.reconciliationResult().classes()) {
                if (c.getCanonicalName().equalsIgnoreCase(classId)
                        || c.getDisplayName().equalsIgnoreCase(classId)
                        || c.getStandardDivisionName().equalsIgnoreCase(classId)) {
                    targetClass = c;
                    break;
                }
            }

            if (targetClass == null && !latest.reconciliationResult().classes().isEmpty()) {
                targetClass = latest.reconciliationResult().classes().get(0);
            }

            if (targetClass == null) {
                sendJsonResponse(exchange, 404, Map.of("status", "NOT_FOUND", "error", "Class " + classId + " not found."));
                return;
            }

            TimetableService.TimetableGrid grid = TimetableService.getClassGrid(
                    latest.schedule(), targetClass, latest.reconciliationResult(), latest.config()
            );

            Map<String, Integer> dailyPeriodsMap = new LinkedHashMap<>();
            for (Day d : latest.config().getDays()) {
                dailyPeriodsMap.put(d.name(), latest.config().getDailyPeriods(d));
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "SUCCESS");
            response.put("classId", targetClass.getCanonicalName());
            response.put("revision", editorService.getCurrentRevision());
            response.put("dailyPeriods", dailyPeriodsMap);
            response.put("grid", grid);
            try {
                ScheduleEditorService.ProtectionsOutcome protOut = editorService.getProtectionsOutcome(targetClass.getCanonicalName());
                response.put("protections", protOut.protections());
                response.put("protectionCounts", protOut.counts());
            } catch (Exception ignored) {
                response.put("protections", Collections.emptyMap());
            }
            response.put("history", editorService.getHistoryStatus());

            sendJsonResponse(exchange, 200, response);
        }
    }

    private class ScheduleTeacherHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            if (latest == null || !latest.isSuccess()) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "No generated timetable is available. Please run generation first."
                ));
                return;
            }

            String query = exchange.getRequestURI().getQuery();
            String teacherCode = null;
            if (query != null && query.contains("code=")) {
                for (String part : query.split("&")) {
                    if (part.startsWith("code=")) {
                        teacherCode = part.substring(5).trim();
                        break;
                    }
                }
            }

            Teacher targetTeacher = null;
            if (teacherCode != null && !teacherCode.isBlank()) {
                for (Teacher t : latest.reconciliationResult().teachers()) {
                    if (t.getCode().equalsIgnoreCase(teacherCode) || t.getFullName().equalsIgnoreCase(teacherCode)) {
                        targetTeacher = t;
                        break;
                    }
                }
            }

            if (targetTeacher == null && !latest.reconciliationResult().teachers().isEmpty()) {
                targetTeacher = latest.reconciliationResult().teachers().get(0);
            }

            if (targetTeacher == null) {
                sendJsonResponse(exchange, 404, Map.of("status", "NOT_FOUND", "error", "Teacher " + teacherCode + " not found."));
                return;
            }

            TimetableService.TimetableGrid grid = TimetableService.getTeacherGrid(
                    latest.schedule(), targetTeacher, latest.config()
            );

            Map<String, Integer> dailyPeriodsMap = new LinkedHashMap<>();
            for (Day d : latest.config().getDays()) {
                dailyPeriodsMap.put(d.name(), latest.config().getDailyPeriods(d));
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "SUCCESS");
            response.put("teacherCode", targetTeacher.getCode());
            response.put("revision", editorService.getCurrentRevision());
            response.put("dailyPeriods", dailyPeriodsMap);
            response.put("grid", grid);

            sendJsonResponse(exchange, 200, response);
        }
    }

    private class ScheduleValidationHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            if (latest == null || latest.validationResult() == null) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "No validation diagnostics available. Generate a timetable first."
                ));
                return;
            }

            ScheduleValidator.ScheduleValidationResult val = latest.validationResult();
            Map<String, Object> validationDto = new LinkedHashMap<>();
            validationDto.put("allHardConstraintsPassed", val.allHardConstraintsPassed());
            validationDto.put("totalHardViolations", val.totalHardViolations());
            validationDto.put("totalSoftPenalty", val.totalSoftPenalty());
            validationDto.put("checks", val.checks());
            validationDto.put("violations", editorService.enrichValidationViolations(
                    val, latest.reconciliationResult(), latest.config()
            ));

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "SUCCESS");
            response.put("revision", editorService.getCurrentRevision());
            response.put("validation", validationDto);

            sendJsonResponse(exchange, 200, response);
        }
    }

    private String extractQueryParam(HttpExchange exchange, String key) {
        String rawQuery = exchange.getRequestURI().getRawQuery();
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                if (key.equals(k)) {
                    String val = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8).trim();
                    return val.isEmpty() ? null : val;
                }
            }
        }
        return null;
    }

    private void sendAnalyticsNotFound(HttpExchange exchange, String message) throws IOException {
        sendJsonResponse(exchange, 404, Map.of(
                "status", "NOT_FOUND",
                "available", false,
                "error", message
        ));
    }

    private class AnalyticsSummaryHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }
            try {
                ScheduleAnalyticsService.AnalyticsBundle bundle = editorService.getOrComputeAnalytics();
                if (bundle == null) {
                    sendJsonResponse(exchange, 200, Map.of(
                            "status", "SUCCESS",
                            "available", false,
                            "message", "No generated timetable is currently in memory."
                    ));
                    return;
                }
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("revision", bundle.revision());
                response.put("isStale", bundle.isStale());
                response.put("computationDurationMs", bundle.computationDurationMs());
                response.put("summary", bundle.overview());
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/analytics/summary", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class AnalyticsClassesHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }
            try {
                ScheduleAnalyticsService.AnalyticsBundle bundle = editorService.getOrComputeAnalytics();
                if (bundle == null) {
                    sendAnalyticsNotFound(exchange, "No generated timetable is available. Generate a timetable first.");
                    return;
                }
                String filterId = extractQueryParam(exchange, "id");
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("revision", bundle.revision());
                if (filterId != null) {
                    ScheduleAnalyticsService.ClassAnalyticsItem match = bundle.classes().stream()
                            .filter(c -> c.classId().equalsIgnoreCase(filterId)
                                    || c.standardDivisionName().equalsIgnoreCase(filterId)
                                    || c.displayName().equalsIgnoreCase(filterId))
                            .findFirst()
                            .orElse(null);
                    if (match == null) {
                        sendAnalyticsNotFound(exchange, "Class analytics not found for id: " + filterId);
                        return;
                    }
                    response.put("classAnalytics", match);
                    response.put("classes", List.of(match));
                } else {
                    response.put("classes", bundle.classes());
                }
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/analytics/classes", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class AnalyticsTeachersHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }
            try {
                ScheduleAnalyticsService.AnalyticsBundle bundle = editorService.getOrComputeAnalytics();
                if (bundle == null) {
                    sendAnalyticsNotFound(exchange, "No generated timetable is available. Generate a timetable first.");
                    return;
                }
                String filterCode = extractQueryParam(exchange, "code");
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("revision", bundle.revision());
                if (filterCode != null) {
                    ScheduleAnalyticsService.TeacherAnalyticsItem match = bundle.teachers().stream()
                            .filter(t -> t.teacherCode().equalsIgnoreCase(filterCode)
                                    || t.teacherName().equalsIgnoreCase(filterCode))
                            .findFirst()
                            .orElse(null);
                    if (match == null) {
                        sendAnalyticsNotFound(exchange, "Teacher analytics not found for code: " + filterCode);
                        return;
                    }
                    response.put("teacherAnalytics", match);
                    response.put("teachers", List.of(match));
                } else {
                    response.put("teachers", bundle.teachers());
                }
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/analytics/teachers", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class AnalyticsSubjectsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }
            try {
                ScheduleAnalyticsService.AnalyticsBundle bundle = editorService.getOrComputeAnalytics();
                if (bundle == null) {
                    sendAnalyticsNotFound(exchange, "No generated timetable is available. Generate a timetable first.");
                    return;
                }
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("revision", bundle.revision());
                response.put("subjects", bundle.subjects());
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/analytics/subjects", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class AnalyticsWorkloadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }
            try {
                ScheduleAnalyticsService.AnalyticsBundle bundle = editorService.getOrComputeAnalytics();
                if (bundle == null) {
                    sendAnalyticsNotFound(exchange, "No generated timetable is available. Generate a timetable first.");
                    return;
                }
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("available", true);
                response.put("revision", bundle.revision());
                response.put("workload", bundle.workload());
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/analytics/workload", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ExportDownloadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            if (latest == null || !latest.isSuccess()) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "No generated schedule output available. Please generate a timetable first."
                ));
                return;
            }

            try {
                editorService.ensureExportsSynced();
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Failed to synchronize exports prior to download", e);
                sendInternalError(exchange, "Failed to refresh export files: " + e.getMessage());
                return;
            }

            String query = exchange.getRequestURI().getRawQuery();
            String type = "excel";
            String classId = null;
            if (query != null && !query.isBlank()) {
                for (String part : query.split("&")) {
                    int eq = part.indexOf('=');
                    if (eq > 0) {
                        String key = URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8).trim();
                        String val = URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8).trim();
                        if ("type".equalsIgnoreCase(key)) type = val;
                        if ("class".equalsIgnoreCase(key) || "classId".equalsIgnoreCase(key)) classId = val;
                    }
                }
            }

            File defaultOutputDir = (latest.outputDir() != null)
                    ? latest.outputDir()
                    : new File(activeModel != null && activeModel.getStructureConfig() != null && activeModel.getStructureConfig().getOutputDir() != null
                    ? activeModel.getStructureConfig().getOutputDir()
                    : "output");

            File targetFile = null;
            String contentType = "application/octet-stream";
            String downloadFilename = null;

            switch (type.toLowerCase()) {
                case "excel" -> {
                    contentType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                    downloadFilename = "SIES_Master_Timetable.xlsx";
                    targetFile = (latest.excelFile() != null)
                            ? latest.excelFile()
                            : new File(defaultOutputDir, "timetable.xlsx");

                    if ((!targetFile.exists() || !targetFile.isFile() || targetFile.length() == 0) && latest.schedule() != null) {
                        try {
                            targetFile = ExcelTimetableExporter.export(
                                    latest.schedule(),
                                    latest.reconciliationResult(),
                                    latest.validationResult(),
                                    latest.config(),
                                    targetFile.getAbsolutePath()
                            );
                        } catch (Exception e) {
                            LOGGER.log(Level.SEVERE, "Failed on-demand Excel export generation", e);
                        }
                    }
                }
                case "student_csv" -> {
                    contentType = "text/csv; charset=UTF-8";
                    downloadFilename = "student_timetable.csv";
                    targetFile = (latest.studentCsvFile() != null)
                            ? latest.studentCsvFile()
                            : new File(defaultOutputDir, "student_timetable.csv");

                    if ((!targetFile.exists() || !targetFile.isFile() || targetFile.length() == 0) && latest.schedule() != null) {
                        try {
                            StudentTimetableCsvExporter.export(
                                    latest.schedule(),
                                    latest.reconciliationResult(),
                                    latest.config(),
                                    targetFile.getAbsolutePath()
                            );
                        } catch (Exception e) {
                            LOGGER.log(Level.SEVERE, "Failed on-demand Student CSV generation", e);
                        }
                    }
                }
                case "teacher_csv" -> {
                    contentType = "text/csv; charset=UTF-8";
                    downloadFilename = "teacher_timetable.csv";
                    targetFile = (latest.teacherCsvFile() != null)
                            ? latest.teacherCsvFile()
                            : new File(defaultOutputDir, "teacher_timetable.csv");

                    if ((!targetFile.exists() || !targetFile.isFile() || targetFile.length() == 0) && latest.schedule() != null) {
                        try {
                            TeacherTimetableCsvExporter.export(
                                    latest.schedule(),
                                    latest.reconciliationResult(),
                                    latest.config(),
                                    targetFile.getAbsolutePath()
                            );
                        } catch (Exception e) {
                            LOGGER.log(Level.SEVERE, "Failed on-demand Teacher CSV generation", e);
                        }
                    }
                }
                case "pdf" -> {
                    contentType = "application/pdf";
                    File pdfDir = (latest.pdfDir() != null)
                            ? latest.pdfDir()
                            : new File(defaultOutputDir, "pdf");

                    SchoolClass targetClass = null;
                    if (latest.reconciliationResult() != null && latest.reconciliationResult().classes() != null) {
                        List<SchoolClass> classes = latest.reconciliationResult().classes();
                        if (classId != null && !classId.isBlank()) {
                            String norm = classId.trim().replace("Class ", "").replace("Class", "").trim();
                            for (SchoolClass sc : classes) {
                                if (sc.getCanonicalName().equalsIgnoreCase(classId)
                                        || sc.getStandardDivisionName().equalsIgnoreCase(classId)
                                        || sc.getDisplayName().equalsIgnoreCase(classId)
                                        || sc.getCanonicalName().equalsIgnoreCase(norm)
                                        || sc.getStandardDivisionName().equalsIgnoreCase(norm)
                                        || sc.getDisplayName().equalsIgnoreCase(norm)
                                        || sc.getStandardDivisionName().replace("-", "").equalsIgnoreCase(norm.replace("-", ""))
                                        || sc.getCanonicalName().replace("-", "").equalsIgnoreCase(norm.replace("-", ""))) {
                                    targetClass = sc;
                                    break;
                                }
                            }
                        } else if (!classes.isEmpty()) {
                            targetClass = classes.get(0);
                        }
                    }

                    if (targetClass != null) {
                        downloadFilename = "Class_" + targetClass.getStandardDivisionName() + "_Timetable.pdf";
                        File candidate1 = new File(pdfDir, targetClass.getStandardDivisionName() + "_Timetable.pdf");
                        File candidate2 = new File(pdfDir, "Class_" + targetClass.getStandardDivisionName() + "_Timetable.pdf");
                        File candidate3 = new File(pdfDir, targetClass.getCanonicalName() + "_Timetable.pdf");
                        File candidate4 = new File(pdfDir, "Class_" + targetClass.getCanonicalName() + "_Timetable.pdf");

                        if (candidate1.exists() && candidate1.isFile() && candidate1.length() > 0) targetFile = candidate1;
                        else if (candidate2.exists() && candidate2.isFile() && candidate2.length() > 0) targetFile = candidate2;
                        else if (candidate3.exists() && candidate3.isFile() && candidate3.length() > 0) targetFile = candidate3;
                        else if (candidate4.exists() && candidate4.isFile() && candidate4.length() > 0) targetFile = candidate4;
                        else if (latest.schedule() != null) {
                            try {
                                if (!pdfDir.exists()) pdfDir.mkdirs();
                                targetFile = candidate1;
                                PdfTimetableExporter.exportClassTimetable(
                                        targetClass,
                                        latest.schedule(),
                                        latest.reconciliationResult(),
                                        latest.config(),
                                        targetFile
                                );
                            } catch (Exception e) {
                                LOGGER.log(Level.SEVERE, "Failed on-demand PDF generation for class " + targetClass.getStandardDivisionName(), e);
                            }
                        }
                    } else if (classId != null && !classId.isBlank()) {
                        sendJsonResponse(exchange, 404, Map.of(
                                "status", "NOT_FOUND",
                                "error", "Requested class '" + classId + "' was not found in the generated timetable schedule."
                        ));
                        return;
                    } else if (pdfDir.exists()) {
                        File[] pdfs = pdfDir.listFiles((d, name) -> name.endsWith(".pdf") && new File(d, name).length() > 0);
                        if (pdfs != null && pdfs.length > 0) {
                            targetFile = pdfs[0];
                            downloadFilename = targetFile.getName();
                        }
                    }
                }
                default -> {
                    sendJsonResponse(exchange, 400, Map.of(
                            "status", "BAD_REQUEST",
                            "error", "Invalid export type '" + type + "'. Supported types: excel, student_csv, teacher_csv, pdf."
                    ));
                    return;
                }
            }

            if (targetFile == null || !targetFile.exists() || !targetFile.isFile() || targetFile.length() == 0) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "Requested export file does not exist on disk or is empty: " + (targetFile != null ? targetFile.getName() : type)
                ));
                return;
            }

            if (downloadFilename == null) {
                downloadFilename = targetFile.getName();
            }

            setCorsHeaders(exchange);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Content-Disposition",
                    "attachment; filename=\"" + downloadFilename + "\"; filename*=UTF-8''" +
                    URLEncoder.encode(downloadFilename, StandardCharsets.UTF_8).replace("+", "%20"));
            exchange.getResponseHeaders().set("Cache-Control", "no-cache, no-store, must-revalidate");

            byte[] bytes = Files.readAllBytes(targetFile.toPath());
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private class ExportOpenFolderHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                editorService.ensureExportsSynced();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Export sync failed before opening folder: " + e.getMessage(), e);
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            File outputDir = (latest != null && latest.outputDir() != null)
                    ? latest.outputDir()
                    : new File(activeModel != null && activeModel.getStructureConfig() != null && activeModel.getStructureConfig().getOutputDir() != null
                    ? activeModel.getStructureConfig().getOutputDir()
                    : "output");
            if (!outputDir.exists()) {
                outputDir.mkdirs();
            }

            boolean opened = false;
            String errorMsg = null;
            try {
                String os = System.getProperty("os.name", "").toLowerCase();
                if (os.contains("win")) {
                    new ProcessBuilder("explorer.exe", outputDir.getCanonicalPath()).start();
                    opened = true;
                } else if (os.contains("mac")) {
                    new ProcessBuilder("open", outputDir.getCanonicalPath()).start();
                    opened = true;
                } else if (os.contains("nix") || os.contains("nux")) {
                    new ProcessBuilder("xdg-open", outputDir.getCanonicalPath()).start();
                    opened = true;
                } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    Desktop.getDesktop().open(outputDir);
                    opened = true;
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to open output directory in native explorer: " + outputDir.getAbsolutePath(), e);
                errorMsg = e.getMessage();
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "SUCCESS");
            response.put("opened", opened);
            response.put("path", outputDir.getAbsolutePath());
            if (errorMsg != null) {
                response.put("error", errorMsg);
            }

            sendJsonResponse(exchange, 200, response);
        }
    }

    private class ExportSyncHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            TimetableService.GenerationResult latest = editorService.getLatestResult();
            if (latest == null || !latest.isSuccess()) {
                sendJsonResponse(exchange, 404, Map.of(
                        "status", "NOT_FOUND",
                        "error", "No active generated timetable available to export."
                ));
                return;
            }

            try {
                ScheduleEditorService.ExportStatus status = editorService.syncExportsNow();
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("message", "All export workbooks, CSV datasets, PDFs, and validation reports synchronized.");
                response.put("exportStatus", status);
                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/export/sync", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ExportStatusHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET");
                return;
            }

            ScheduleEditorService.ExportStatus status = editorService.getExportStatus();
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "SUCCESS");
            response.put("exportStatus", status);
            sendJsonResponse(exchange, 200, response);
        }
    }

    // =========================================================================
    // School Setup & Inputs Workspace Request Handlers (Batch 1)
    // =========================================================================

    private Map<String, Object> buildModelDto(ManualTimetableModel model) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("startStandard", model.getStartStandard());
        dto.put("endStandard", model.getEndStandard());
        dto.put("standardDivisions", model.getStandardDivisionsCount());

        List<String> classes = model.getGeneratedClasses().stream()
                .map(SchoolClass::getStandardDivisionName)
                .toList();
        dto.put("classes", classes);

        List<Map<String, Object>> subjectsList = new ArrayList<>();
        for (Subject s : model.getSubjects()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("code", s.getNormalizedName());
            sm.put("name", s.getName());
            sm.put("category", s.getCategory() != null ? s.getCategory().name() : "CORE_ACADEMIC");
            sm.put("isLab", s.isRequiresLab());
            sm.put("isLinguistic", model.isLinguisticSubject(s));
            subjectsList.add(sm);
        }
        dto.put("subjects", subjectsList);
        dto.put("linguisticSubjects", new ArrayList<>(model.getLinguisticSubjects()));

        List<Map<String, Object>> profsList = new ArrayList<>();
        for (ManualTimetableModel.ProfessorEntry p : model.getProfessors()) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("code", p.getCode());
            pm.put("name", p.getName());
            pm.put("freeTeacher", p.isFreeTeacher());
            pm.put("classTeacherOf", p.getClassTeacherOf() != null ? p.getClassTeacherOf().getStandardDivisionName() : null);
            pm.put("totalWorkload", p.calculateTotalWorkload());

            List<Map<String, Object>> allocs = new ArrayList<>();
            for (ManualTimetableModel.AllocationEntry a : p.getAllocations()) {
                Map<String, Object> am = new LinkedHashMap<>();
                am.put("subjectCode", a.getSubject().getNormalizedName());
                am.put("subjectName", a.getSubject().getName());
                am.put("weeklyLectures", a.getWeeklyLectures());
                List<String> targetCls = a.getTargetClasses().stream()
                        .map(SchoolClass::getStandardDivisionName)
                        .toList();
                am.put("classes", targetCls);
                allocs.add(am);
            }
            pm.put("allocations", allocs);
            profsList.add(pm);
        }
        dto.put("professors", profsList);

        Map<String, Object> bell = new LinkedHashMap<>();
        List<String> days = model.getDays().stream().map(Enum::name).toList();
        bell.put("days", days);
        bell.put("periodsPerDay", model.getPeriodsPerDay());
        bell.put("weeklyRequiredPeriodsPerClass", model.getWeeklyRequiredPeriodsPerClass());
        bell.put("recessAfterPeriod", model.getRecessAfterPeriod());
        Map<String, Integer> dailyPeriods = new LinkedHashMap<>();
        Map<String, Integer> recessOverrides = new LinkedHashMap<>();
        Map<String, Boolean> dailyRecessEnabled = new LinkedHashMap<>();
        Map<String, Integer> dailyRecessDurations = new LinkedHashMap<>();
        for (Day d : model.getDays()) {
            dailyPeriods.put(d.name(), model.getDailyPeriod(d));
            recessOverrides.put(d.name(), model.getDailyRecessPosition(d));
            dailyRecessEnabled.put(d.name(), model.isRecessEnabled(d));
            dailyRecessDurations.put(d.name(), model.getDailyRecessDuration(d));
        }
        bell.put("dailyPeriods", dailyPeriods);
        bell.put("recessOverrides", recessOverrides);
        bell.put("dailyRecessEnabled", dailyRecessEnabled);
        bell.put("dailyRecessAfterPeriod", recessOverrides);
        bell.put("dailyRecessDurations", dailyRecessDurations);
        bell.put("syncWeekdayLectures", model.isSyncWeekdayLectures());
        bell.put("syncWeekdayRecess", model.isSyncWeekdayRecess());
        bell.put("syncSaturdayLectures", model.isSyncSaturdayLectures());
        bell.put("syncSaturdayRecess", model.isSyncSaturdayRecess());
        bell.put("saturdayLecturesSourceDay", model.getSaturdayLecturesSourceDay() != null ? model.getSaturdayLecturesSourceDay().name() : null);
        bell.put("saturdayRecessSourceDay", model.getSaturdayRecessSourceDay() != null ? model.getSaturdayRecessSourceDay().name() : null);
        bell.put("saturdayEnabled", days.contains("SATURDAY"));
        bell.put("schoolStartTime", model.getSchoolStartTime());
        bell.put("saturdayStartTime", model.getSaturdayStartTime());
        bell.put("defaultPeriodDuration", model.getDefaultPeriodDuration());
        bell.put("passingTime", model.getPassingTime());
        bell.put("recessDuration", model.getRecessDuration());
        bell.put("shortBreakEnabled", model.isShortBreakEnabled());
        bell.put("shortBreakAfterPeriod", model.getShortBreakAfterPeriod());
        bell.put("shortBreakDuration", model.getShortBreakDuration());
        bell.put("periodDurationOverrides", model.getPeriodDurationOverrides());
        bell.put("periodTimeOverrides", model.getPeriodTimeOverrides());

        SchoolConfig tmpCfg = model.buildSchoolConfig();
        Map<String, Object> computedTimings = new LinkedHashMap<>();
        computedTimings.put("weekday", tmpCfg.computePeriodTimings(Day.MONDAY));
        computedTimings.put("saturday", tmpCfg.computePeriodTimings(Day.SATURDAY));
        computedTimings.put("recessWeekday", tmpCfg.getRecessTiming(Day.MONDAY));
        computedTimings.put("recessSaturday", tmpCfg.getRecessTiming(Day.SATURDAY));
        bell.put("computedTimings", computedTimings);

        dto.put("bellSchedule", bell);
        dto.put("constraints", buildConstraintsDto(model));
        dto.put("synchronizedActivities", model.getSynchronizedActivities().stream().map(SynchronizedActivity::toMap).toList());

        return dto;
    }

    private Map<String, Object> buildConstraintsDto(ManualTimetableModel model) {
        Map<String, Object> root = new LinkedHashMap<>();

        Map<String, Object> hc = new LinkedHashMap<>();
        addHardConstraintInfo(hc, "H1", "Class Teacher First Period Allocation",
                "Prioritizes assigning class teachers to their designated class during the first morning instructional period (Period 1).",
                false, model.isHardConstraintEnabled("H1"), null);

        Map<String, Object> h2Params = new LinkedHashMap<>();
        h2Params.put("maxContinuousLectures", model.getH2MaxContinuousLectures());
        addHardConstraintInfo(hc, "H2", "Teacher Continuous Lecture Limit",
                "Restricts consecutive teaching periods before a recess break to prevent teacher fatigue.",
                false, model.isHardConstraintEnabled("H2"), h2Params);

        addHardConstraintInfo(hc, "H3", "Class Slot Capacity & Integrity",
                "Non-negotiable schedule integrity rule: exactly one subject and teacher must occupy every instructional class slot.",
                true, true, null);

        addHardConstraintInfo(hc, "H4", "No Teacher Double-Booking",
                "Non-negotiable physical impossibility constraint: no teacher may be assigned to multiple classrooms simultaneously.",
                true, true, null);

        Map<String, Object> h5Params = new LinkedHashMap<>();
        h5Params.put("maxConcurrentLabClasses", model.getH5MaxConcurrentLabClasses());
        addHardConstraintInfo(hc, "H5", "Computer Lab Exclusivity",
                "Resource bottleneck rule: caps simultaneous computer sessions to the physical capacity of the school lab.",
                false, model.isHardConstraintEnabled("H5"), h5Params);

        Map<String, Object> h6Params = new LinkedHashMap<>();
        h6Params.put("prohibitedPeriod", model.getH6ProhibitedPeriod());
        addHardConstraintInfo(hc, "H6", "Physical Education Period Prohibition",
                "Protective scheduling rule: prevents strenuous outdoor physical education during the specified school period.",
                false, model.isHardConstraintEnabled("H6"), h6Params);

        addHardConstraintInfo(hc, "H7", "Physical Education Post-Recess Prohibition",
                "Health & safety rule: strictly prohibits physical education immediately after the recess/lunch break.",
                false, model.isHardConstraintEnabled("H7"), null);

        Map<String, Object> h8Params = new LinkedHashMap<>();
        h8Params.put("maxActivityPeriodsPerDay", model.getH8MaxActivityPeriodsPerDay());
        addHardConstraintInfo(hc, "H8", "Maximum Daily Activity Periods",
                "Curriculum balance rule: limits total non-academic activity periods (P.E., Computer, Art, Craft, Music, Library) scheduled per class per day.",
                false, model.isHardConstraintEnabled("H8"), h8Params);

        addHardConstraintInfo(hc, "H9", "Exact Curriculum Allotment Fulfillment",
                "Non-negotiable syllabus requirement: every approved teaching allocation must be scheduled exactly to its approved weekly period count.",
                true, true, null);

        addHardConstraintInfo(hc, "H10", "P.E. & Computer Recess Partition",
                "Fatigue management rule: partitions physical education and computer lab sessions across recess on days when both occur.",
                false, model.isHardConstraintEnabled("H10"), null);

        addHardConstraintInfo(hc, "H11", "Repeated Daily Lectures Separated by Recess",
                "When a regular (non-lab) subject has two lectures on the same day, schedules one before recess and one after recess using the configured recess position.",
                false, model.isHardConstraintEnabled("H11"), null);

        addHardConstraintInfo(hc, "H12", "Exact Daily Theory Subject Distribution",
                "Limits each regular theory subject per division independently: 1–5 weekly lectures allow at most 1 per day; 6+ weekly lectures allow at most 2 per day (practical/lab subjects exempt).",
                false, model.isHardConstraintEnabled("H12"), null);

        addHardConstraintInfo(hc, "H13", "Standard-Wide Synchronized Activities",
                "Schedules configured group activities (e.g., Scouts & Guides) simultaneously across all participating divisions on the exact same day, start period, and duration.",
                false, model.isHardConstraintEnabled("H13"), null);

        root.put("hardConstraints", hc);

        Map<String, Object> sc = new LinkedHashMap<>();
        addSoftConstraintInfo(sc, "S1", "Even Weekly Subject Distribution",
                "Evenly spaces subject lectures across days of the week rather than bunching them consecutively.",
                model.isSoftConstraintEnabled("S1"), model.getSoftConstraintWeight("S1", 100), 100);

        addSoftConstraintInfo(sc, "S2", "Non-Consecutive Days for 2-Period Subjects",
                "Separates 2-period subjects by at least one intervening day for optimal pedagogical retention.",
                model.isSoftConstraintEnabled("S2"), model.getSoftConstraintWeight("S2", 80), 80);

        addSoftConstraintInfo(sc, "S3", "Spacing Between Repeated Subject Lectures",
                "Spaces multi-period subjects (3+ periods/week) across the week and avoids consecutive-day clustering.",
                model.isSoftConstraintEnabled("S3"), model.getSoftConstraintWeight("S3", 50), 50);

        addSoftConstraintInfo(sc, "S4", "Teacher Daily Workload Balance",
                "Minimizes variance in daily teaching periods per teacher across the working week.",
                model.isSoftConstraintEnabled("S4"), model.getSoftConstraintWeight("S4", 40), 40);

        addSoftConstraintInfo(sc, "S5", "Teacher Idle Gap Minimization",
                "Minimizes unassigned idle gap periods between a teacher's first and last class each day.",
                model.isSoftConstraintEnabled("S5"), model.getSoftConstraintWeight("S5", 30), 30);

        addSoftConstraintInfo(sc, "S6", "Class Academic Variety & Sequencing",
                "Avoids clustering more than 3 consecutive heavy academic periods without a co-curricular, special, or linguistic break.",
                model.isSoftConstraintEnabled("S6"), model.getSoftConstraintWeight("S6", 20), 20);

        Map<String, Object> s7Extra = new LinkedHashMap<>();
        s7Extra.put("mode", model.getS7ConsecutiveMode());
        addSoftConstraintInfo(sc, "S7", "Same-Subject Consecutive Periods",
                "Avoids or prohibits scheduling two regular lectures of the same subject consecutively (practical/lab blocks remain exempt).",
                model.isSoftConstraintEnabled("S7"), model.getSoftConstraintWeight("S7", 70), 70, s7Extra);

        Map<String, Object> s8Extra = new LinkedHashMap<>();
        s8Extra.put("avoidConsecutiveLanguages", model.isS8AvoidConsecutiveLanguages());
        s8Extra.put("maxLanguagesPerDaySoft", model.getS8MaxLanguagesPerDaySoft());
        addSoftConstraintInfo(sc, "S8", "Language Subject Distribution",
                "Spreads configured language subjects (School Setup -> Subjects) to avoid consecutive language periods and excessive daily clustering.",
                model.isSoftConstraintEnabled("S8"), model.getSoftConstraintWeight("S8", 45), 45, s8Extra);

        addSoftConstraintInfo(sc, "S9", "General Weekly Subject Spread",
                "Encourages scheduling every non-lab subject with weekly periods >= active school days at least once on each active day.",
                model.isSoftConstraintEnabled("S9"), model.getSoftConstraintWeight("S9", 35), 35);

        root.put("softConstraints", sc);
        return root;
    }

    private void addHardConstraintInfo(Map<String, Object> target, String id, String name, String desc,
                                       boolean mandatory, boolean enabled, Map<String, Object> extraParams) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", id);
        info.put("name", name);
        info.put("description", desc);
        info.put("mandatory", mandatory);
        info.put("enabled", mandatory || enabled);
        if (extraParams != null) {
            info.putAll(extraParams);
        }
        target.put(id, info);
    }

    private void addSoftConstraintInfo(Map<String, Object> target, String id, String name, String desc,
                                       boolean enabled, int weight, int defaultWeight) {
        addSoftConstraintInfo(target, id, name, desc, enabled, weight, defaultWeight, null);
    }

    private void addSoftConstraintInfo(Map<String, Object> target, String id, String name, String desc,
                                       boolean enabled, int weight, int defaultWeight, Map<String, Object> extraParams) {
        boolean implementedInSolver = id.matches("S[1-9]");
        boolean isS7Hard = "S7".equals(id) && extraParams != null
                && SchoolConfig.S7_MODE_HARD.equals(extraParams.get("mode"));
        boolean activeInSolver = implementedInSolver && (isS7Hard || (enabled && weight > 0));
        String implStatus = !implementedInSolver
                ? "NOT_IMPLEMENTED"
                : (activeInSolver ? "IMPLEMENTED_AND_EVALUATED" : "DISABLED");

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("id", id);
        info.put("name", name);
        info.put("description", desc);
        info.put("enabled", implementedInSolver && (isS7Hard || enabled));
        info.put("weight", implementedInSolver ? weight : 0);
        info.put("defaultWeight", defaultWeight);
        info.put("implementationStatus", implStatus);
        info.put("activeInSolver", activeInSolver);
        if (extraParams != null) {
            info.putAll(extraParams);
        }

        switch (id) {
            case "S1" -> {
                info.put("canonicalDefinition", "Subject Lectures Evenly Distributed Throughout the Week (<=1/day if K<=days, <=2/day if K>days).");
                info.put("hasDefinitionConflict", false);
            }
            case "S2" -> {
                info.put("canonicalDefinition", "Non-Consecutive Days for 2-Period Subjects (target gap >= 2 days between lessons).");
                info.put("hasDefinitionConflict", false);
            }
            case "S3" -> {
                info.put("canonicalDefinition", "Spacing Between Repeated Subject Lectures (K>=3 balanced pigeonhole spacing avoiding consecutive-day clusters).");
                info.put("hasDefinitionConflict", false);
            }
            case "S4" -> {
                info.put("canonicalDefinition", "Teacher Daily Workload Balance around weekly mean L_t / days (L1 linear deviation in solver & validator).");
                info.put("hasDefinitionConflict", false);
            }
            case "S5" -> {
                info.put("canonicalDefinition", "Teacher Idle Gap Minimization (minimizes unassigned gap periods between a teacher's first and last class per day).");
                info.put("hasDefinitionConflict", false);
            }
            case "S6" -> {
                info.put("canonicalDefinition", "Class Academic Variety & Sequencing (penalizes >3 consecutive heavy academic periods without co-curricular, special, or linguistic breaks).");
                info.put("hasDefinitionConflict", false);
            }
            case "S7" -> {
                info.put("canonicalDefinition", "Same-Subject Consecutive Periods (OFF / SOFT / HARD; exempts practical/lab blocks; recess breaks sessions).");
                info.put("hasDefinitionConflict", false);
            }
            case "S8" -> {
                info.put("canonicalDefinition", "Language Subject Distribution driven by subjects.linguistic (avoids consecutive language periods and daily clustering above soft threshold).");
                info.put("hasDefinitionConflict", false);
            }
            case "S9" -> {
                info.put("canonicalDefinition", "General Weekly Subject Spread (encourages at least 1 period per active day for non-lab subjects with weekly allocation >= active days).");
                info.put("hasDefinitionConflict", false);
            }
            default -> info.put("hasDefinitionConflict", false);
        }

        target.put(id, info);
    }

    private static int requireInt(Object val, String fieldName) {
        if (val instanceof Number n) {
            double dv = n.doubleValue();
            if (!Double.isFinite(dv) || Math.floor(dv) != dv) {
                throw new IllegalArgumentException(fieldName + " must be a whole integer (received " + val + ").");
            }
            return n.intValue();
        }
        throw new IllegalArgumentException(fieldName + " must be an integer (received " + (val == null ? "null" : val) + ").");
    }

    private void applyConstraintsMap(Map<?, ?> cMap, ManualTimetableModel model) {
        if (cMap == null) return;

        // Hard constraints
        Object hcObj = cMap.get("hardConstraints");
        if (hcObj == null) hcObj = cMap.get("hard_constraints");
        if (hcObj instanceof Map<?, ?> hcMap) {
            for (Map.Entry<?, ?> e : hcMap.entrySet()) {
                String id = e.getKey().toString().trim().toUpperCase();
                if (e.getValue() instanceof Map<?, ?> em) {
                    if (em.containsKey("enabled") && em.get("enabled") != null) {
                        boolean en = Boolean.parseBoolean(em.get("enabled").toString());
                        model.setHardConstraintEnabled(id, en);
                    }
                    if ("H2".equalsIgnoreCase(id) && em.containsKey("maxContinuousLectures")) {
                        model.setH2MaxContinuousLectures(requireInt(em.get("maxContinuousLectures"), "H2.maxContinuousLectures"));
                    } else if ("H2".equalsIgnoreCase(id) && em.containsKey("max_continuous_lectures")) {
                        model.setH2MaxContinuousLectures(requireInt(em.get("max_continuous_lectures"), "H2.max_continuous_lectures"));
                    }
                    if ("H5".equalsIgnoreCase(id) && em.containsKey("maxConcurrentLabClasses")) {
                        model.setH5MaxConcurrentLabClasses(requireInt(em.get("maxConcurrentLabClasses"), "H5.maxConcurrentLabClasses"));
                    } else if ("H5".equalsIgnoreCase(id) && em.containsKey("max_concurrent_lab_classes")) {
                        model.setH5MaxConcurrentLabClasses(requireInt(em.get("max_concurrent_lab_classes"), "H5.max_concurrent_lab_classes"));
                    }
                    if ("H6".equalsIgnoreCase(id) && em.containsKey("prohibitedPeriod")) {
                        model.setH6ProhibitedPeriod(requireInt(em.get("prohibitedPeriod"), "H6.prohibitedPeriod"));
                    } else if ("H6".equalsIgnoreCase(id) && em.containsKey("prohibited_period")) {
                        model.setH6ProhibitedPeriod(requireInt(em.get("prohibited_period"), "H6.prohibited_period"));
                    }
                    if ("H8".equalsIgnoreCase(id) && em.containsKey("maxActivityPeriodsPerDay")) {
                        model.setH8MaxActivityPeriodsPerDay(requireInt(em.get("maxActivityPeriodsPerDay"), "H8.maxActivityPeriodsPerDay"));
                    } else if ("H8".equalsIgnoreCase(id) && em.containsKey("max_activity_periods_per_day")) {
                        model.setH8MaxActivityPeriodsPerDay(requireInt(em.get("max_activity_periods_per_day"), "H8.max_activity_periods_per_day"));
                    }
                } else if (e.getValue() instanceof Boolean b) {
                    model.setHardConstraintEnabled(id, b);
                }
            }
        }

        // Soft constraints
        Object scObj = cMap.get("softConstraints");
        if (scObj == null) scObj = cMap.get("soft_constraints");
        if (scObj instanceof Map<?, ?> scMap) {
            for (Map.Entry<?, ?> e : scMap.entrySet()) {
                String id = e.getKey().toString().trim().toUpperCase();
                if (!id.matches("S[1-9]")) {
                    continue;
                }
                if (e.getValue() instanceof Map<?, ?> em) {
                    boolean hasEnabled = em.containsKey("enabled");
                    boolean hasWeight = em.containsKey("weight");
                    boolean hasMode = em.containsKey("mode");
                    Integer parsedWeight = hasWeight ? requireInt(em.get("weight"), id + ".weight") : null;
                    if (parsedWeight != null) {
                        model.setSoftConstraintWeight(id, parsedWeight);
                        if (parsedWeight == 0 && !("S7".equals(id) && hasMode && SchoolConfig.S7_MODE_HARD.equalsIgnoreCase(String.valueOf(em.get("mode"))))) {
                            model.setSoftConstraintEnabled(id, false);
                        } else if (!hasEnabled && !hasMode) {
                            model.setSoftConstraintEnabled(id, true);
                        }
                    }
                    if ("S7".equals(id) && hasMode && em.get("mode") != null) {
                        String normMode = SchoolConfig.normalizeS7Mode(em.get("mode").toString());
                        model.setS7ConsecutiveMode(normMode);
                    } else if (hasEnabled) {
                        Object enObj = em.get("enabled");
                        if (enObj == null) {
                            throw new IllegalArgumentException(id + ".enabled cannot be null.");
                        }
                        boolean reqEnabled = Boolean.parseBoolean(enObj.toString());
                        int curWeight = parsedWeight != null ? parsedWeight : model.getSoftConstraintWeight(id, 50);
                        model.setSoftConstraintEnabled(id, reqEnabled && curWeight > 0);
                    }
                    if ("S8".equals(id)) {
                        Object avoidObj = em.containsKey("avoidConsecutiveLanguages") ? em.get("avoidConsecutiveLanguages") : em.get("avoid_consecutive_languages");
                        if (avoidObj != null) {
                            model.setS8AvoidConsecutiveLanguages(Boolean.parseBoolean(avoidObj.toString()));
                        }
                        Object maxObj = em.containsKey("maxLanguagesPerDaySoft") ? em.get("maxLanguagesPerDaySoft") : em.get("max_languages_per_day_soft");
                        if (maxObj != null) {
                            model.setS8MaxLanguagesPerDaySoft(requireInt(maxObj, "S8.maxLanguagesPerDaySoft"));
                        }
                    }
                } else if (e.getValue() instanceof Boolean b) {
                    model.setSoftConstraintEnabled(id, b);
                }
            }
        }

        // Backward-compatible weights map (all S1..S9; rejects negative or >500 weights)
        if (cMap.containsKey("weights") && cMap.get("weights") instanceof Map<?, ?> wMap) {
            for (Map.Entry<?, ?> e : wMap.entrySet()) {
                String id = e.getKey().toString().trim().toUpperCase();
                if (!id.matches("S[1-9]")) {
                    continue;
                }
                int w = requireInt(e.getValue(), "weights." + id);
                model.setSoftConstraintWeight(id, w);
                if (!("S7".equals(id) && SchoolConfig.S7_MODE_HARD.equals(model.getS7ConsecutiveMode()))) {
                    model.setSoftConstraintEnabled(id, w > 0);
                }
            }
        }
    }

    private class ConstraintsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            try {
                if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                    Map<String, Object> response = new LinkedHashMap<>();
                    response.put("status", "SUCCESS");
                    synchronized (activeModel) {
                        response.put("constraints", buildConstraintsDto(activeModel));
                    }
                    sendJsonResponse(exchange, 200, response);
                } else if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    String body = readBody(exchange);
                    Map<String, Object> constraintsDto;
                    synchronized (activeModel) {
                        if (!body.isBlank()) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> payload = objectMapper.readValue(body, Map.class);
                            applyConstraintsMap(payload, activeModel);
                            if (activeConfigFile != null) {
                                activeModel.persistScheduleToConfigFile(activeConfigFile);
                            }
                            editorService.markScheduleStale();
                        }
                        constraintsDto = buildConstraintsDto(activeModel);
                    }
                    Map<String, Object> response = new LinkedHashMap<>();
                    response.put("status", "SUCCESS");
                    response.put("message", "Constraints configuration updated successfully.");
                    response.put("constraints", constraintsDto);
                    sendJsonResponse(exchange, 200, response);
                } else {
                    sendMethodNotAllowed(exchange, "GET, POST");
                }
            } catch (IllegalArgumentException e) {
                LOGGER.log(Level.WARNING, "Bad request in /api/constraints: " + e.getMessage());
                sendJsonResponse(exchange, 400, Map.of(
                        "status", "ERROR",
                        "error", e.getMessage()
                ));
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/constraints", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private Map<String, Object> buildValidationDto(ManualTimetableModel.ValidationReport rep) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("isValid", rep.isValid());
        v.put("errors", rep.errors());
        v.put("warnings", rep.warnings());
        v.put("notices", rep.notices());
        v.put("totalAvailablePeriods", rep.totalAvailablePeriods());
        v.put("weeklyRequiredPeriods", rep.weeklyRequiredPeriods());
        v.put("totalClasses", rep.totalClasses());
        v.put("totalProfessors", rep.totalProfessors());
        v.put("totalSubjects", rep.totalSubjects());
        return v;
    }

    private class SetupModelHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            String method = exchange.getRequestMethod().toUpperCase();

            try {
                if ("GET".equals(method)) {
                    ManualTimetableModel.ValidationReport rep;
                    Map<String, Object> modelDto;
                    synchronized (activeModel) {
                        rep = activeModel.validate();
                        modelDto = buildModelDto(activeModel);
                    }
                    Map<String, Object> response = new LinkedHashMap<>();
                    response.put("status", "SUCCESS");
                    response.put("model", modelDto);
                    response.put("validation", buildValidationDto(rep));
                    sendJsonResponse(exchange, 200, response);
                } else if ("POST".equals(method)) {
                    String body = readBody(exchange);
                    if (body.isBlank()) {
                        sendBadRequest(exchange, "Empty request body");
                        return;
                    }

                    @SuppressWarnings("unchecked")
                    Map<String, Object> payload = objectMapper.readValue(body, Map.class);
                    ManualTimetableModel.ValidationReport rep;
                    Map<String, Object> modelDto;
                    synchronized (activeModel) {
                        // 1. Academic Structure
                        if (payload.containsKey("startStandard") && payload.containsKey("endStandard")) {
                            int start = requireInt(payload.get("startStandard"), "startStandard");
                            int end = requireInt(payload.get("endStandard"), "endStandard");
                            activeModel.setStandardRange(start, end);
                        }

                        if (payload.containsKey("standardDivisions") && payload.get("standardDivisions") instanceof Map<?, ?> divMap) {
                            for (Map.Entry<?, ?> entry : divMap.entrySet()) {
                                int std = Integer.parseInt(entry.getKey().toString());
                                int count = requireInt(entry.getValue(), "standardDivisions." + std);
                                activeModel.setDivisionsCount(std, count);
                            }
                        }

                    // 2. Bell Schedule
                    if (payload.containsKey("bellSchedule") && payload.get("bellSchedule") instanceof Map<?, ?> bellMap) {
                        // Pre-parse and validate all bell schedule day/recess changes before mutating activeModel
                        List<Day> effectiveDays = new ArrayList<>(activeModel.getDays());
                        if (bellMap.containsKey("days") && bellMap.get("days") instanceof List<?> dayList) {
                            List<Day> newDays = new ArrayList<>();
                            for (Object dObj : dayList) {
                                try {
                                    newDays.add(Day.valueOf(dObj.toString().trim().toUpperCase()));
                                } catch (Exception ignored) {}
                            }
                            if (!newDays.isEmpty()) {
                                effectiveDays = newDays;
                            }
                        }

                        int previousPpd = activeModel.getPeriodsPerDay();
                        boolean hasPpd = bellMap.containsKey("periodsPerDay");
                        int ppd = hasPpd ? ((Number) bellMap.get("periodsPerDay")).intValue() : previousPpd;
                        if (hasPpd && (ppd < 1 || ppd > 12)) {
                            throw new IllegalArgumentException("Teaching periods per day must be between 1 and 12 (received " + ppd + ").");
                        }

                        Map<Day, Integer> effectiveDailyPeriods = new LinkedHashMap<>();
                        for (Day d : Day.values()) {
                            effectiveDailyPeriods.put(d, hasPpd ? ppd : activeModel.getDailyPeriod(d));
                        }
                        boolean applyDpMap = false;
                        if (bellMap.containsKey("dailyPeriods") && bellMap.get("dailyPeriods") instanceof Map<?, ?> dpMap) {
                            boolean isUniformDp = true;
                            Integer uniformVal = null;
                            for (Object v : dpMap.values()) {
                                if (v instanceof Number n) {
                                    int val = n.intValue();
                                    if (uniformVal == null) {
                                        uniformVal = val;
                                    } else if (uniformVal != val) {
                                        isUniformDp = false;
                                        break;
                                    }
                                }
                            }
                            if (!hasPpd || !isUniformDp || (uniformVal != null && uniformVal == ppd)) {
                                applyDpMap = true;
                                for (Map.Entry<?, ?> entry : dpMap.entrySet()) {
                                    try {
                                        Day d = Day.valueOf(entry.getKey().toString().trim().toUpperCase());
                                        int count = ((Number) entry.getValue()).intValue();
                                        if (count < 0 || count > 12) {
                                            throw new IllegalArgumentException("Daily periods for " + d + " must be between 0 and 12 (received " + count + ").");
                                        }
                                        effectiveDailyPeriods.put(d, count);
                                    } catch (IllegalArgumentException e) {
                                        throw e;
                                    } catch (Exception ignored) {}
                                }
                            }
                        }

                        Map<Day, Boolean> effectiveRecessEnabled = new LinkedHashMap<>();
                        for (Day d : Day.values()) {
                            effectiveRecessEnabled.put(d, activeModel.isRecessEnabled(d));
                        }
                        Set<Day> explicitRecessEnabledDays = new HashSet<>();
                        if (bellMap.containsKey("dailyRecessEnabled") && bellMap.get("dailyRecessEnabled") instanceof Map<?, ?> dreMap) {
                            for (Map.Entry<?, ?> entry : dreMap.entrySet()) {
                                try {
                                    Day d = Day.valueOf(entry.getKey().toString().trim().toUpperCase());
                                    effectiveRecessEnabled.put(d, Boolean.parseBoolean(entry.getValue().toString()));
                                    explicitRecessEnabledDays.add(d);
                                } catch (Exception ignored) {}
                            }
                        }

                        Map<Day, Integer> effectiveRecessPos = new LinkedHashMap<>();
                        for (Day d : Day.values()) {
                            effectiveRecessPos.put(d, activeModel.getDailyRecessOverrides().getOrDefault(d, activeModel.getRecessAfterPeriod()));
                        }

                        boolean hasPerDayRecessOverride = false;
                        boolean hasWeekdayRecessOverride = false;
                        Set<Day> explicitRecessPosDays = new HashSet<>();
                        if (bellMap.containsKey("recessOverrides") && bellMap.get("recessOverrides") instanceof Map<?, ?> recMap) {
                            for (Map.Entry<?, ?> entry : recMap.entrySet()) {
                                try {
                                    Day d = Day.valueOf(entry.getKey().toString().trim().toUpperCase());
                                    int p = ((Number) entry.getValue()).intValue();
                                    if (p > 0) {
                                        effectiveRecessPos.put(d, p);
                                        explicitRecessPosDays.add(d);
                                        hasPerDayRecessOverride = true;
                                        if (ManualTimetableModel.isWeekday(d)) hasWeekdayRecessOverride = true;
                                    }
                                } catch (Exception ignored) {}
                            }
                        }
                        if (bellMap.containsKey("dailyRecessAfterPeriod") && bellMap.get("dailyRecessAfterPeriod") instanceof Map<?, ?> drapMap) {
                            for (Map.Entry<?, ?> entry : drapMap.entrySet()) {
                                try {
                                    Day d = Day.valueOf(entry.getKey().toString().trim().toUpperCase());
                                    int p = ((Number) entry.getValue()).intValue();
                                    if (p > 0) {
                                        effectiveRecessPos.put(d, p);
                                        explicitRecessPosDays.add(d);
                                        hasPerDayRecessOverride = true;
                                        if (ManualTimetableModel.isWeekday(d)) hasWeekdayRecessOverride = true;
                                    }
                                } catch (Exception ignored) {}
                            }
                        }

                        // Synchronization preferences
                        boolean syncWeekdayLectures = bellMap.containsKey("syncWeekdayLectures") && bellMap.get("syncWeekdayLectures") != null
                                ? Boolean.parseBoolean(bellMap.get("syncWeekdayLectures").toString())
                                : activeModel.isSyncWeekdayLectures();
                        boolean syncWeekdayRecess = bellMap.containsKey("syncWeekdayRecess") && bellMap.get("syncWeekdayRecess") != null
                                ? Boolean.parseBoolean(bellMap.get("syncWeekdayRecess").toString())
                                : activeModel.isSyncWeekdayRecess();
                        boolean syncSaturdayLectures = bellMap.containsKey("syncSaturdayLectures") && bellMap.get("syncSaturdayLectures") != null
                                ? Boolean.parseBoolean(bellMap.get("syncSaturdayLectures").toString())
                                : activeModel.isSyncSaturdayLectures();
                        boolean syncSaturdayRecess = bellMap.containsKey("syncSaturdayRecess") && bellMap.get("syncSaturdayRecess") != null
                                ? Boolean.parseBoolean(bellMap.get("syncSaturdayRecess").toString())
                                : activeModel.isSyncSaturdayRecess();

                        Day satLectureSource = activeModel.getSaturdayLecturesSourceDay();
                        if (bellMap.containsKey("saturdayLecturesSourceDay")) {
                            Object raw = bellMap.get("saturdayLecturesSourceDay");
                            if (raw == null || raw.toString().isBlank()) {
                                satLectureSource = null;
                            } else {
                                satLectureSource = SchoolConfig.parseWeekdayOrNull(raw.toString());
                                if (satLectureSource == null) {
                                    throw new IllegalArgumentException(
                                            "Invalid saturdayLecturesSourceDay (" + raw + "): must be a weekday (MONDAY–FRIDAY).");
                                }
                            }
                        }

                        Day satRecessSource = activeModel.getSaturdayRecessSourceDay();
                        if (bellMap.containsKey("saturdayRecessSourceDay")) {
                            Object raw = bellMap.get("saturdayRecessSourceDay");
                            if (raw == null || raw.toString().isBlank()) {
                                satRecessSource = null;
                            } else {
                                satRecessSource = SchoolConfig.parseWeekdayOrNull(raw.toString());
                                if (satRecessSource == null) {
                                    throw new IllegalArgumentException(
                                            "Invalid saturdayRecessSourceDay (" + raw + "): must be a weekday (MONDAY–FRIDAY).");
                                }
                            }
                        }

                        Map<Day, Integer> effectiveRecessDurations = new LinkedHashMap<>();
                        for (Day d : Day.values()) {
                            effectiveRecessDurations.put(d, activeModel.getDailyRecessDuration(d));
                        }
                        boolean hasDailyRecessDurations = bellMap.containsKey("dailyRecessDurations")
                                && bellMap.get("dailyRecessDurations") instanceof Map<?, ?>;
                        if (hasDailyRecessDurations) {
                            Map<?, ?> drdMap = (Map<?, ?>) bellMap.get("dailyRecessDurations");
                            for (Map.Entry<?, ?> entry : drdMap.entrySet()) {
                                try {
                                    Day d = Day.valueOf(entry.getKey().toString().trim().toUpperCase());
                                    int dur = ((Number) entry.getValue()).intValue();
                                    if (dur < 5 || dur > 90) {
                                        throw new IllegalArgumentException(String.format(
                                                "Recess duration for %s must be between 5 and 90 minutes (received %d).",
                                                d.getDisplayName(), dur));
                                    }
                                    effectiveRecessDurations.put(d, dur);
                                } catch (IllegalArgumentException e) {
                                    throw e;
                                } catch (Exception ignored) {}
                            }
                        }

                        Integer reqRecessAfter = bellMap.containsKey("recessAfterPeriod") && bellMap.get("recessAfterPeriod") instanceof Number rn
                                ? rn.intValue()
                                : null;
                        if (reqRecessAfter != null && !hasWeekdayRecessOverride && syncWeekdayRecess) {
                            for (Day d : Day.values()) {
                                if (ManualTimetableModel.isWeekday(d)) {
                                    effectiveRecessPos.put(d, reqRecessAfter);
                                }
                            }
                        }

                        // Validate active weekdays according to independent weekday synchronization flags
                        Boolean refWeekdayEnabled = null;
                        Day refWeekdayEnabledDay = null;
                        Integer refWeekdayPos = null;
                        Day refWeekdayPosDay = null;
                        Integer refWeekdayDur = null;
                        Day refWeekdayDurDay = null;
                        Integer refWeekdayPeriods = null;
                        Day refWeekdayPeriodsDay = null;
                        List<Day> activeWeekdays = effectiveDays.stream()
                                .filter(ManualTimetableModel::isWeekday)
                                .toList();
                        for (Day d : activeWeekdays) {
                            boolean en = Boolean.TRUE.equals(effectiveRecessEnabled.get(d));
                            int dp = effectiveDailyPeriods.getOrDefault(d, 0);
                            if (dp < 1 || dp > 12) {
                                throw new IllegalArgumentException(String.format(
                                        "Teaching periods for %s must be between 1 and 12 (received %d).",
                                        d.getDisplayName(), dp));
                            }
                            if (syncWeekdayLectures) {
                                if (refWeekdayPeriods == null) {
                                    refWeekdayPeriods = dp;
                                    refWeekdayPeriodsDay = d;
                                } else if (refWeekdayPeriods != dp) {
                                    throw new IllegalArgumentException(String.format(
                                            "Inconsistent weekday lecture count: Monday through Friday must share the same number of periods when weekday lecture synchronization is enabled (%d on %s vs %d on %s).",
                                            refWeekdayPeriods, refWeekdayPeriodsDay.getDisplayName(),
                                            dp, d.getDisplayName()));
                                }
                            }
                            if (dp <= 1 && en) {
                                throw new IllegalArgumentException(String.format(
                                        "Invalid recess placement for %s: Day only has %d period, so recess cannot be scheduled. Please disable recess for %s.",
                                        d.getDisplayName(), dp, d.getDisplayName()));
                            }
                            if (syncWeekdayRecess) {
                                if (refWeekdayEnabled == null) {
                                    refWeekdayEnabled = en;
                                    refWeekdayEnabledDay = d;
                                } else if (refWeekdayEnabled != en) {
                                    throw new IllegalArgumentException(String.format(
                                            "Inconsistent weekday recess configuration: Monday through Friday must share the same recess enabled setting (%s has recess %s, %s has recess %s).",
                                            refWeekdayEnabledDay.getDisplayName(), refWeekdayEnabled ? "enabled" : "disabled",
                                            d.getDisplayName(), en ? "enabled" : "disabled"));
                                }
                            }
                            if (en) {
                                int rp = effectiveRecessPos.getOrDefault(d, reqRecessAfter != null ? reqRecessAfter : activeModel.getRecessAfterPeriod());
                                int rdVal = effectiveRecessDurations.getOrDefault(d, activeModel.getRecessDuration());
                                if (syncWeekdayRecess) {
                                    if (refWeekdayPos == null) {
                                        refWeekdayPos = rp;
                                        refWeekdayPosDay = d;
                                        refWeekdayDur = rdVal;
                                        refWeekdayDurDay = d;
                                    } else {
                                        if (refWeekdayPos != rp) {
                                            throw new IllegalArgumentException(String.format(
                                                    "Inconsistent weekday recess placement: Monday through Friday must share identical recess placement (Period %d on %s vs Period %d on %s).",
                                                    refWeekdayPos, refWeekdayPosDay.getDisplayName(),
                                                    rp, d.getDisplayName()));
                                        }
                                        if (refWeekdayDur != rdVal) {
                                            throw new IllegalArgumentException(String.format(
                                                    "Inconsistent weekday recess duration: Monday through Friday must share identical recess duration (%d min on %s vs %d min on %s).",
                                                    refWeekdayDur, refWeekdayDurDay.getDisplayName(),
                                                    rdVal, d.getDisplayName()));
                                        }
                                    }
                                }
                                if (rp < 1 || rp >= dp) {
                                    throw new IllegalArgumentException(String.format(
                                            "Recess placement (%d) for %s must be between period 1 and %d (daily periods: %d).",
                                            rp, d.getDisplayName(), Math.max(1, dp - 1), dp));
                                }
                                if (rdVal < 5 || rdVal > 90) {
                                    throw new IllegalArgumentException(String.format(
                                            "Recess duration for %s must be between 5 and 90 minutes (received %d).",
                                            d.getDisplayName(), rdVal));
                                }
                            }
                        }

                        // Validate non-weekday days (e.g., Saturday) with independent or synchronized rules
                        for (Day d : effectiveDays) {
                            if (ManualTimetableModel.isWeekday(d)) continue;
                            int dp = effectiveDailyPeriods.getOrDefault(d, 0);
                            if (dp < 1 || dp > 12) {
                                throw new IllegalArgumentException(String.format(
                                        "Teaching periods for %s must be between 1 and 12 (received %d).",
                                        d.getDisplayName(), dp));
                            }
                            if (d == Day.SATURDAY && syncSaturdayLectures) {
                                Day src = syncWeekdayLectures
                                        ? (satLectureSource != null && activeWeekdays.contains(satLectureSource)
                                                ? satLectureSource
                                                : (activeWeekdays.isEmpty() ? null : activeWeekdays.get(0)))
                                        : satLectureSource;
                                if (src == null || !activeWeekdays.contains(src)) {
                                    throw new IllegalArgumentException(
                                            "Saturday lecture synchronization requires an explicit active weekday reference day (MONDAY–FRIDAY) when weekday lecture synchronization is disabled.");
                                }
                                int srcDp = effectiveDailyPeriods.getOrDefault(src, 0);
                                if (dp != srcDp) {
                                    throw new IllegalArgumentException(String.format(
                                            "Inconsistent Saturday lecture count: Saturday (%d periods) must match reference day %s (%d periods) when Saturday lecture synchronization is enabled.",
                                            dp, src.getDisplayName(), srcDp));
                                }
                                satLectureSource = src;
                            }

                            if (d == Day.SATURDAY && syncSaturdayRecess) {
                                Day src = syncWeekdayRecess
                                        ? (satRecessSource != null && activeWeekdays.contains(satRecessSource)
                                                ? satRecessSource
                                                : (activeWeekdays.isEmpty() ? null : activeWeekdays.get(0)))
                                        : satRecessSource;
                                if (src == null || !activeWeekdays.contains(src)) {
                                    throw new IllegalArgumentException(
                                            "Saturday recess synchronization requires an explicit active weekday reference day (MONDAY–FRIDAY) when weekday recess synchronization is disabled.");
                                }
                                boolean satEn = Boolean.TRUE.equals(effectiveRecessEnabled.get(d));
                                boolean srcEn = Boolean.TRUE.equals(effectiveRecessEnabled.get(src));
                                if (satEn != srcEn) {
                                    throw new IllegalArgumentException(String.format(
                                            "Inconsistent Saturday recess configuration: Saturday recess (%s) must match reference day %s (%s).",
                                            satEn ? "enabled" : "disabled", src.getDisplayName(), srcEn ? "enabled" : "disabled"));
                                }
                                if (satEn) {
                                    int satRp = effectiveRecessPos.getOrDefault(d, activeModel.getRecessAfterPeriod());
                                    int srcRp = effectiveRecessPos.getOrDefault(src, activeModel.getRecessAfterPeriod());
                                    int satDur = effectiveRecessDurations.getOrDefault(d, activeModel.getRecessDuration());
                                    int srcDur = effectiveRecessDurations.getOrDefault(src, activeModel.getRecessDuration());
                                    if (dp <= 1) {
                                        throw new IllegalArgumentException(String.format(
                                                "Invalid recess placement for %s: Day only has %d period, so recess cannot be scheduled.",
                                                d.getDisplayName(), dp));
                                    }
                                    if (satRp != srcRp) {
                                        throw new IllegalArgumentException(String.format(
                                                "Inconsistent Saturday recess placement: Saturday (Period %d) must match reference day %s (Period %d).",
                                                satRp, src.getDisplayName(), srcRp));
                                    }
                                    if (satDur != srcDur) {
                                        throw new IllegalArgumentException(String.format(
                                                "Inconsistent Saturday recess duration: Saturday (%d min) must match reference day %s (%d min).",
                                                satDur, src.getDisplayName(), srcDur));
                                    }
                                    if (satRp < 1 || satRp >= dp) {
                                        throw new IllegalArgumentException(String.format(
                                                "Recess placement (%d) for %s must be between period 1 and %d (daily periods: %d).",
                                                satRp, d.getDisplayName(), dp - 1, dp));
                                    }
                                }
                                satRecessSource = src;
                                continue;
                            }

                            if (d == Day.SATURDAY && dp <= 4 && !explicitRecessEnabledDays.contains(d)) {
                                effectiveRecessEnabled.put(d, false);
                            }
                            if (dp <= 1 && !explicitRecessEnabledDays.contains(d)) {
                                effectiveRecessEnabled.put(d, false);
                            }
                            boolean en = Boolean.TRUE.equals(effectiveRecessEnabled.get(d));
                            if (en) {
                                if (dp <= 1) {
                                    throw new IllegalArgumentException(String.format(
                                            "Invalid recess placement for %s: Day only has %d period, so recess cannot be scheduled. Please disable recess for %s.",
                                            d.getDisplayName(), dp, d.getDisplayName()));
                                }
                                int rp = effectiveRecessPos.getOrDefault(d, reqRecessAfter != null ? reqRecessAfter : activeModel.getRecessAfterPeriod());
                                if (!explicitRecessPosDays.contains(d) && rp >= dp) {
                                    rp = Math.max(1, dp - 1);
                                    effectiveRecessPos.put(d, rp);
                                }
                                if (rp < 1 || rp >= dp) {
                                    throw new IllegalArgumentException(String.format(
                                            "Recess placement (%d) for %s must be between period 1 and %d (daily periods: %d).",
                                            rp, d.getDisplayName(), dp - 1, dp));
                                }
                            } else if (dp > 1) {
                                // Keep stored placeholder position inside valid range when recess is disabled
                                int rp = effectiveRecessPos.getOrDefault(d, 1);
                                if (rp < 1 || rp >= dp) {
                                    effectiveRecessPos.put(d, Math.max(1, dp - 1));
                                }
                            }
                        }

                        // Validate global recessAfterPeriod against weekday periods (only when weekday recess sync is ON)
                        if (reqRecessAfter != null) {
                            if (syncWeekdayRecess && !activeWeekdays.isEmpty()) {
                                if (Boolean.TRUE.equals(refWeekdayEnabled)) {
                                    int minWeekdayPpd = activeWeekdays.stream()
                                            .mapToInt(d -> effectiveDailyPeriods.getOrDefault(d, 0))
                                            .filter(p -> p > 0)
                                            .min().orElse(ppd);
                                    if (minWeekdayPpd > 1 && (reqRecessAfter < 1 || reqRecessAfter >= minWeekdayPpd)) {
                                        throw new IllegalArgumentException(String.format(
                                                "Recess placement (%d) for Monday–Friday must be between period 1 and %d.",
                                                reqRecessAfter, minWeekdayPpd - 1));
                                    }
                                } else if (reqRecessAfter < 1 || reqRecessAfter > 11) {
                                    throw new IllegalArgumentException(String.format(
                                            "Recess placement (%d) must be between period 1 and 11.", reqRecessAfter));
                                }
                            } else if (reqRecessAfter < 1 || reqRecessAfter > 11) {
                                throw new IllegalArgumentException(String.format(
                                        "Recess placement (%d) must be between period 1 and 11.", reqRecessAfter));
                            }
                        }

                        // Commit validated bell schedule mutations to activeModel
                        activeModel.setSyncWeekdayLectures(syncWeekdayLectures);
                        activeModel.setSyncWeekdayRecess(syncWeekdayRecess);
                        activeModel.setSyncSaturdayLectures(syncSaturdayLectures);
                        activeModel.setSyncSaturdayRecess(syncSaturdayRecess);
                        activeModel.setSaturdayLecturesSourceDay(satLectureSource);
                        activeModel.setSaturdayRecessSourceDay(satRecessSource);
                        if (bellMap.containsKey("days") && bellMap.get("days") instanceof List<?>) {
                            activeModel.setDays(effectiveDays);
                        }
                        if (hasPpd && !applyDpMap) {
                            activeModel.setPeriodsPerDay(ppd);
                        }
                        if (applyDpMap) {
                            for (Map.Entry<Day, Integer> entry : effectiveDailyPeriods.entrySet()) {
                                if (((Map<?, ?>) bellMap.get("dailyPeriods")).containsKey(entry.getKey().name())) {
                                    activeModel.setDailyPeriod(entry.getKey(), entry.getValue());
                                }
                            }
                        }

                        if (bellMap.containsKey("weeklyRequiredPeriodsPerClass")) {
                            activeModel.setWeeklyRequiredPeriodsPerClass(((Number) bellMap.get("weeklyRequiredPeriodsPerClass")).intValue());
                        }

                        if (reqRecessAfter != null) {
                            activeModel.setRecessAfterPeriod(reqRecessAfter);
                        } else if (refWeekdayPos != null) {
                            activeModel.setRecessAfterPeriod(refWeekdayPos);
                        }

                        if (hasPerDayRecessOverride || (reqRecessAfter != null && !hasWeekdayRecessOverride && syncWeekdayRecess) || !bellMap.containsKey("dailyRecessEnabled")) {
                            for (Map.Entry<Day, Integer> entry : effectiveRecessPos.entrySet()) {
                                if (entry.getValue() != null && entry.getValue() > 0) {
                                    activeModel.setDailyRecessOverride(entry.getKey(), entry.getValue());
                                }
                            }
                        } else {
                            // Still persist clamped disabled placeholder values so stale positions are never left behind
                            for (Day d : effectiveDays) {
                                if (!ManualTimetableModel.isWeekday(d) && !Boolean.TRUE.equals(effectiveRecessEnabled.get(d))) {
                                    Integer pos = effectiveRecessPos.get(d);
                                    if (pos != null && pos > 0) {
                                        activeModel.setDailyRecessOverride(d, pos);
                                    }
                                }
                            }
                        }

                        if (bellMap.containsKey("dailyRecessEnabled")) {
                            for (Map.Entry<Day, Boolean> entry : effectiveRecessEnabled.entrySet()) {
                                activeModel.setDailyRecessEnabled(entry.getKey(), Boolean.TRUE.equals(entry.getValue()));
                            }
                        }

                        if (bellMap.containsKey("recessDuration")) {
                            int rd = ((Number) bellMap.get("recessDuration")).intValue();
                            if (rd < 5 || rd > 90) {
                                throw new IllegalArgumentException("Recess duration must be between 5 and 90 minutes (received " + rd + ").");
                            }
                            if (!hasDailyRecessDurations && syncWeekdayRecess) {
                                activeModel.setRecessDurationOnly(rd);
                                for (Day wd : Day.values()) {
                                    if (ManualTimetableModel.isWeekday(wd)) {
                                        activeModel.setDailyRecessDuration(wd, rd);
                                    }
                                }
                                if (syncSaturdayRecess) {
                                    activeModel.setDailyRecessDuration(Day.SATURDAY, rd);
                                }
                            } else {
                                activeModel.setRecessDurationOnly(rd);
                            }
                        }

                        if (hasDailyRecessDurations) {
                            for (Map.Entry<Day, Integer> entry : effectiveRecessDurations.entrySet()) {
                                activeModel.setDailyRecessDuration(entry.getKey(), entry.getValue());
                            }
                        }

                        if (bellMap.containsKey("schoolStartTime") && bellMap.get("schoolStartTime") != null) {
                            String st = bellMap.get("schoolStartTime").toString().trim();
                            if (!st.matches("^\\d{1,2}:\\d{2}$")) {
                                throw new IllegalArgumentException("School start time must be in HH:mm format (received " + st + ").");
                            }
                            activeModel.setSchoolStartTime(st);
                        }

                        if (bellMap.containsKey("saturdayStartTime") && bellMap.get("saturdayStartTime") != null) {
                            String sst = bellMap.get("saturdayStartTime").toString().trim();
                            if (!sst.matches("^\\d{1,2}:\\d{2}$")) {
                                throw new IllegalArgumentException("Saturday start time must be in HH:mm format (received " + sst + ").");
                            }
                            activeModel.setSaturdayStartTime(sst);
                        }

                        if (bellMap.containsKey("defaultPeriodDuration")) {
                            int dpd = ((Number) bellMap.get("defaultPeriodDuration")).intValue();
                            if (dpd < 15 || dpd > 120) {
                                throw new IllegalArgumentException("Default period duration must be between 15 and 120 minutes (received " + dpd + ").");
                            }
                            activeModel.setDefaultPeriodDuration(dpd);
                        }

                        if (bellMap.containsKey("passingTime")) {
                            activeModel.setPassingTime(((Number) bellMap.get("passingTime")).intValue());
                        }

                        if (bellMap.containsKey("shortBreakEnabled")) {
                            activeModel.setShortBreakEnabled(Boolean.parseBoolean(bellMap.get("shortBreakEnabled").toString()));
                        }

                        if (bellMap.containsKey("shortBreakAfterPeriod")) {
                            activeModel.setShortBreakAfterPeriod(((Number) bellMap.get("shortBreakAfterPeriod")).intValue());
                        }

                        if (bellMap.containsKey("shortBreakDuration")) {
                            activeModel.setShortBreakDuration(((Number) bellMap.get("shortBreakDuration")).intValue());
                        }

                        if (bellMap.containsKey("periodDurationOverrides") && bellMap.get("periodDurationOverrides") instanceof Map<?, ?> pdoMap) {
                            for (Map.Entry<?, ?> entry : pdoMap.entrySet()) {
                                try {
                                    int p = Integer.parseInt(entry.getKey().toString());
                                    int dur = ((Number) entry.getValue()).intValue();
                                    activeModel.setPeriodDurationOverride(p, dur);
                                } catch (Exception ignored) {}
                            }
                        }

                        if (bellMap.containsKey("periodTimeOverrides") && bellMap.get("periodTimeOverrides") instanceof Map<?, ?> ptoMap) {
                            for (Map.Entry<?, ?> entry : ptoMap.entrySet()) {
                                try {
                                    int p = Integer.parseInt(entry.getKey().toString());
                                    activeModel.setPeriodTimeOverride(p, entry.getValue() != null ? entry.getValue().toString() : "");
                                } catch (Exception ignored) {}
                            }
                        }
                    }

                    // 3. Subjects
                    if (payload.containsKey("linguisticSubjects") && payload.get("linguisticSubjects") instanceof List<?> lingList) {
                        List<String> lingNames = new ArrayList<>();
                        for (Object o : lingList) {
                            if (o != null && !o.toString().trim().isEmpty()) {
                                lingNames.add(o.toString().trim());
                            }
                        }
                        activeModel.setLinguisticSubjects(lingNames);
                    }
                    if (payload.containsKey("subjects") && payload.get("subjects") instanceof List<?> subList) {
                        Set<String> prevLing = new LinkedHashSet<>(activeModel.getLinguisticSubjects());
                        activeModel.clearSubjects();
                        Set<String> updatedLing = new LinkedHashSet<>();
                        for (Object sObj : subList) {
                            if (sObj instanceof Map<?, ?> sm) {
                                String code = sm.get("code") != null ? sm.get("code").toString() : "";
                                String name = sm.get("name") != null ? sm.get("name").toString() : code;
                                String catStr = sm.get("category") != null ? sm.get("category").toString() : "CORE_ACADEMIC";
                                SubjectCategory cat;
                                try {
                                    cat = SubjectCategory.valueOf(catStr.toUpperCase());
                                } catch (Exception e) {
                                    cat = SubjectCategory.CORE_ACADEMIC;
                                }
                                boolean isLab = Boolean.TRUE.equals(sm.get("isLab"));
                                boolean isLing = sm.containsKey("isLinguistic")
                                        ? Boolean.TRUE.equals(sm.get("isLinguistic"))
                                        : prevLing.contains(code.toUpperCase().trim());
                                if (isLing) {
                                    updatedLing.add(code.toUpperCase().trim());
                                }
                                activeModel.addSubject(new Subject(name, code, cat, isLab, isLing));
                            }
                        }
                        if (!payload.containsKey("linguisticSubjects")) {
                            activeModel.setLinguisticSubjects(updatedLing);
                        }
                    }

                    // 4. Faculty & Allocations
                    if (payload.containsKey("professors") && payload.get("professors") instanceof List<?> profList) {
                        activeModel.clearProfessors();
                        for (Object pObj : profList) {
                            if (pObj instanceof Map<?, ?> pm) {
                                String code = pm.get("code") != null ? pm.get("code").toString() : "";
                                String name = pm.get("name") != null ? pm.get("name").toString() : code;
                                boolean free = Boolean.TRUE.equals(pm.get("freeTeacher"));
                                String ctOf = pm.get("classTeacherOf") != null ? pm.get("classTeacherOf").toString() : null;

                                ManualTimetableModel.ProfessorEntry prof = new ManualTimetableModel.ProfessorEntry(name, code, free);
                                if (ctOf != null && !ctOf.isBlank()) {
                                    SchoolClass sc = activeModel.findClass(ctOf);
                                    if (sc != null) prof.setClassTeacherOf(sc);
                                }

                                if (pm.containsKey("allocations") && pm.get("allocations") instanceof List<?> aList) {
                                    for (Object aObj : aList) {
                                        if (aObj instanceof Map<?, ?> am) {
                                            String sCode = am.get("subjectCode") != null ? am.get("subjectCode").toString() : "";
                                            Subject subj = activeModel.findSubject(sCode);
                                            if (subj == null) {
                                                subj = new Subject(sCode, sCode, SubjectCategory.CORE_ACADEMIC, false,
                                                        activeModel.getLinguisticSubjects().contains(sCode.toUpperCase().trim()));
                                                activeModel.addSubject(subj);
                                            }
                                            int weekly = am.get("weeklyLectures") != null ? ((Number) am.get("weeklyLectures")).intValue() : 1;
                                            List<SchoolClass> targetClasses = new ArrayList<>();
                                            if (am.get("classes") instanceof List<?> cList) {
                                                for (Object cObj : cList) {
                                                    SchoolClass sc = activeModel.findClass(cObj.toString());
                                                    if (sc != null) targetClasses.add(sc);
                                                }
                                            }
                                            prof.addAllocation(new ManualTimetableModel.AllocationEntry(subj, targetClasses, weekly));
                                        }
                                    }
                                }
                                activeModel.addProfessor(prof);
                            }
                        }
                    }

                        // 5. Constraints
                        if (payload.containsKey("constraints") && payload.get("constraints") instanceof Map<?, ?> cMap) {
                            applyConstraintsMap(cMap, activeModel);
                        }

                        // 6. Standard-Wide Synchronized Activities (v1.4.4)
                        Object rawSyncActs = payload.containsKey("synchronizedActivities")
                                ? payload.get("synchronizedActivities")
                                : payload.get("synchronized_activities");
                        if (rawSyncActs instanceof List<?> actList) {
                            List<SynchronizedActivity> parsedActs = new ArrayList<>();
                            for (Object item : actList) {
                                if (item instanceof Map<?, ?> am) {
                                    parsedActs.add(SynchronizedActivity.fromMap(am));
                                } else {
                                    throw new IllegalArgumentException("Each synchronized activity entry must be an object.");
                                }
                            }
                            activeModel.setSynchronizedActivities(parsedActs);
                        }

                        if (activeConfigFile != null) {
                            activeModel.persistScheduleToConfigFile(activeConfigFile);
                        }
                        editorService.markScheduleStale();
                        rep = activeModel.validate();
                        modelDto = buildModelDto(activeModel);
                    }
                    Map<String, Object> response = new LinkedHashMap<>();
                    response.put("status", "SUCCESS");
                    response.put("message", "Model configuration updated and validated successfully.");
                    response.put("model", modelDto);
                    response.put("validation", buildValidationDto(rep));
                    sendJsonResponse(exchange, 200, response);
                } else {
                    sendMethodNotAllowed(exchange, "GET, POST");
                }
            } catch (IllegalArgumentException e) {
                LOGGER.log(Level.WARNING, "Bad request in /api/setup/model: " + e.getMessage());
                sendJsonResponse(exchange, 400, Map.of(
                        "status", "ERROR",
                        "error", e.getMessage()
                ));
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/setup/model", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class SetupResetHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                ManualTimetableModel.ValidationReport rep;
                Map<String, Object> modelDto;
                synchronized (activeModel) {
                    activeModel.loadDefaultSchoolPreset();
                    if (activeConfigFile != null) {
                        activeModel.persistScheduleToConfigFile(activeConfigFile);
                    }
                    editorService.markScheduleStale();
                    rep = activeModel.validate();
                    modelDto = buildModelDto(activeModel);
                }

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("message", "Reset active model to default SIES APJ School preset.");
                response.put("model", modelDto);
                response.put("validation", buildValidationDto(rep));

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/setup/reset", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class SetupValidateHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod()) && !"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "GET, POST");
                return;
            }

            try {
                ManualTimetableModel.ValidationReport rep;
                synchronized (activeModel) {
                    rep = activeModel.validate();
                }

                Map<String, Object> response = new LinkedHashMap<>();
                response.put("status", "SUCCESS");
                response.put("validation", buildValidationDto(rep));

                sendJsonResponse(exchange, 200, response);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/setup/validate", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    // =========================================================================
    // Smart Timetable Editing Request Handlers
    // =========================================================================

    private record ParsedSlotInput(String day, int period) {}

    private ParsedSlotInput parseSlotInput(Map<String, Object> slotMap, String label) {
        if (slotMap == null) {
            throw new IllegalArgumentException(label + " slot specification is required.");
        }
        Object dayObj = slotMap.get("day");
        Object periodObj = slotMap.get("period");
        if (dayObj == null || dayObj.toString().isBlank()) {
            throw new IllegalArgumentException(label + ".day is required.");
        }
        if (!(periodObj instanceof Number num)) {
            throw new IllegalArgumentException(label + ".period must be an integer.");
        }
        return new ParsedSlotInput(dayObj.toString().trim().toUpperCase(), num.intValue());
    }

    private class ScheduleEditValidateHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);

                String classId = req.get("classId") != null ? req.get("classId").toString() : null;
                @SuppressWarnings("unchecked")
                Map<String, Object> srcMap = (Map<String, Object>) req.get("source");
                @SuppressWarnings("unchecked")
                Map<String, Object> tgtMap = (Map<String, Object>) req.get("target");
                ParsedSlotInput src = parseSlotInput(srcMap, "source");
                ParsedSlotInput tgt = parseSlotInput(tgtMap, "target");

                String operation = req.get("operation") != null ? req.get("operation").toString() : null;
                ScheduleEditorService.EditValidationOutcome outcome = editorService.validateEdit(
                        classId, src.day(), src.period(), tgt.day(), tgt.period(), operation
                );

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("isValid", outcome.isValid());
                resp.put("hardViolations", outcome.hardViolations());
                resp.put("errors", outcome.errors());
                resp.put("warnings", outcome.warnings());
                resp.put("preview", outcome.preview());

                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/edit/validate", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleEditApplyHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);

                String classId = req.get("classId") != null ? req.get("classId").toString() : null;
                @SuppressWarnings("unchecked")
                Map<String, Object> srcMap = (Map<String, Object>) req.get("source");
                @SuppressWarnings("unchecked")
                Map<String, Object> tgtMap = (Map<String, Object>) req.get("target");
                ParsedSlotInput src = parseSlotInput(srcMap, "source");
                ParsedSlotInput tgt = parseSlotInput(tgtMap, "target");

                Long expectedRev = null;
                if (req.get("expectedRevision") instanceof Number n) {
                    expectedRev = n.longValue();
                }

                String operation = req.get("operation") != null ? req.get("operation").toString() : null;
                ScheduleEditorService.EditApplyOutcome outcome = editorService.applyEdit(
                        classId, src.day(), src.period(), tgt.day(), tgt.period(), expectedRev, operation
                );

                if (!outcome.accepted()) {
                    Map<String, Object> rejected = new LinkedHashMap<>();
                    rejected.put("status", "REJECTED");
                    rejected.put("error", outcome.message());
                    rejected.put("violations", outcome.violations());
                    rejected.put("preview", outcome.preview());
                    sendJsonResponse(exchange, 400, rejected);
                    return;
                }

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("message", outcome.message());
                resp.put("revision", outcome.revision());
                resp.put("exportsSynced", outcome.exportsSynced());
                resp.put("exportsPending", outcome.exportsPending());
                resp.put("history", editorService.getHistoryStatus());
                resp.put("preview", outcome.preview());

                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/edit/apply", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleEditDestinationsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);

                String classId = req.get("classId") != null ? req.get("classId").toString() : null;
                @SuppressWarnings("unchecked")
                Map<String, Object> srcMap = (Map<String, Object>) req.get("source");
                ParsedSlotInput src = parseSlotInput(srcMap, "source");

                ScheduleEditorService.DestinationsOutcome outcome = editorService.evaluateDestinations(
                        classId, src.day(), src.period()
                );

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("classId", outcome.classId());
                resp.put("classDisplayName", outcome.classDisplayName());
                resp.put("sourceLocation", outcome.sourceLocation());
                resp.put("sourceAssignment", outcome.sourceAssignment());
                resp.put("revision", outcome.revision());
                resp.put("destinations", outcome.destinations());

                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/edit/destinations", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleEditSuggestionsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);

                String classId = req.get("classId") != null ? req.get("classId").toString() : null;
                @SuppressWarnings("unchecked")
                Map<String, Object> srcMap = (Map<String, Object>) req.get("source");
                ParsedSlotInput src = parseSlotInput(srcMap, "source");

                String prefSubject = req.get("preferredSubject") != null ? req.get("preferredSubject").toString() : null;
                String prefTeacher = req.get("preferredTeacherCode") != null ? req.get("preferredTeacherCode").toString() : null;
                int limit = (req.get("limit") instanceof Number n) ? n.intValue() : 15;

                ScheduleEditorService.SuggestionsOutcome outcome = editorService.suggestReplacements(
                        classId, src.day(), src.period(), prefSubject, prefTeacher, limit
                );

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("classId", outcome.classId());
                resp.put("classDisplayName", outcome.classDisplayName());
                resp.put("sourceLocation", outcome.sourceLocation());
                resp.put("sourceAssignment", outcome.sourceAssignment());
                resp.put("revision", outcome.revision());
                resp.put("totalEvaluatedCount", outcome.totalEvaluatedCount());
                resp.put("totalValidCount", outcome.totalValidCount());
                resp.put("rawValidCount", outcome.rawValidCount());
                resp.put("noOpExcludedCount", outcome.noOpExcludedCount());
                resp.put("duplicatesRemovedCount", outcome.duplicatesRemovedCount());
                resp.put("rejectedCountsByRule", outcome.rejectedCountsByRule());
                resp.put("contextNotes", outcome.contextNotes());
                resp.put("suggestions", outcome.suggestions());

                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/edit/suggestions", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleProtectionsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                try {
                    String classId = extractQueryParam(exchange, "classId");
                    ScheduleEditorService.ProtectionsOutcome out = editorService.getProtectionsOutcome(classId);
                    Map<String, Object> resp = new LinkedHashMap<>();
                    resp.put("status", "SUCCESS");
                    resp.put("revision", out.revision());
                    resp.put("counts", out.counts());
                    resp.put("protections", out.protections());
                    sendJsonResponse(exchange, 200, resp);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    sendBadRequest(exchange, e.getMessage());
                } catch (Exception e) {
                    LOGGER.log(Level.SEVERE, "Error in GET /api/schedule/protections", e);
                    sendInternalError(exchange, e.getMessage());
                }
                return;
            }
            if ("POST".equalsIgnoreCase(method)) {
                try {
                    String body = readBody(exchange);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> req = objectMapper.readValue(body, Map.class);
                    String classId = req.get("classId") != null ? req.get("classId").toString() : null;
                    String day = req.get("day") != null ? req.get("day").toString() : null;
                    if (!(req.get("period") instanceof Number pNum)) {
                        throw new IllegalArgumentException("period must be an integer.");
                    }
                    String level = req.get("protectionLevel") != null ? req.get("protectionLevel").toString() : "FLEXIBLE";

                    ScheduleEditorService.ProtectionsOutcome out = editorService.setSlotProtection(classId, day, pNum.intValue(), level);
                    Map<String, Object> resp = new LinkedHashMap<>();
                    resp.put("status", "SUCCESS");
                    resp.put("revision", out.revision());
                    resp.put("counts", out.counts());
                    resp.put("protections", out.protections());
                    sendJsonResponse(exchange, 200, resp);
                } catch (ScheduleEditorService.ConcurrentEditException e) {
                    sendConflict(exchange, e.getMessage());
                } catch (IllegalArgumentException | IllegalStateException e) {
                    sendBadRequest(exchange, e.getMessage());
                } catch (Exception e) {
                    LOGGER.log(Level.SEVERE, "Error in POST /api/schedule/protections", e);
                    sendInternalError(exchange, e.getMessage());
                }
                return;
            }
            sendMethodNotAllowed(exchange, "GET, POST");
        }
    }

    private class ScheduleRepairPreviewHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = (body == null || body.isBlank()) ? Collections.emptyMap() : objectMapper.readValue(body, Map.class);

                String trigger = req.get("trigger") != null ? req.get("trigger").toString() : "SWAP";
                String classId = req.get("classId") != null ? req.get("classId").toString() : null;

                @SuppressWarnings("unchecked")
                Map<String, Object> srcMap = (Map<String, Object>) req.get("source");
                @SuppressWarnings("unchecked")
                Map<String, Object> tgtMap = (Map<String, Object>) req.get("target");
                ParsedSlotInput src = srcMap != null ? parseSlotInput(srcMap, "source") : null;
                ParsedSlotInput tgt = tgtMap != null ? parseSlotInput(tgtMap, "target") : null;

                Integer targetAllocId = (req.get("targetAllocationId") instanceof Number n) ? n.intValue() : null;
                Integer timeLimitSec = (req.get("timeLimitSeconds") instanceof Number n) ? n.intValue() : null;

                ScheduleEditorService.RepairPreviewOutcome out = editorService.previewRepair(
                        classId,
                        trigger,
                        src != null ? src.day() : null,
                        src != null ? src.period() : null,
                        tgt != null ? tgt.day() : null,
                        tgt != null ? tgt.period() : null,
                        targetAllocId,
                        timeLimitSec
                );
                com.sies.timetable.solver.AdaptiveRepairSolver.RepairResult r = out.repair();

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("proposalId", out.proposalId());
                resp.put("baseRevision", out.baseRevision());
                resp.put("repairStatus", r.status().name());
                resp.put("strategyUsed", r.strategyUsed().name());
                resp.put("canApply", r.canApply());
                resp.put("independentValidationPassed", r.independentValidationPassed());
                resp.put("message", r.message());
                resp.put("trigger", r.trigger() != null ? r.trigger().name() : null);
                resp.put("classId", r.classId());
                resp.put("source", r.source());
                resp.put("target", r.target());
                resp.put("movedAssignments", r.movedAssignments());
                resp.put("affectedTeachers", r.affectedTeachers());
                resp.put("affectedClasses", r.affectedClasses());
                resp.put("affectedPeriods", r.affectedPeriods());
                resp.put("conflicts", r.conflicts());
                resp.put("metrics", r.metrics());
                resp.put("attemptHistory", r.attemptHistory());
                resp.put("totalElapsedMs", r.totalElapsedMs());
                resp.put("modelValidationError", r.modelValidationError());

                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/repair/preview", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleRepairCancelHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }
            try {
                ScheduleEditorService.RepairCancelOutcome out = editorService.cancelRepair();
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("cancelSignaled", out.cancelSignaled());
                resp.put("repairRunning", out.repairRunning());
                resp.put("message", out.message());
                sendJsonResponse(exchange, 200, resp);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/repair/cancel", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleRepairApplyHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);
                String proposalId = req.get("proposalId") != null ? req.get("proposalId").toString() : null;
                Long expectedRev = (req.get("expectedRevision") instanceof Number n) ? n.longValue() : null;

                ScheduleEditorService.RepairApplyOutcome outcome = editorService.applyRepair(proposalId, expectedRev);
                if (!outcome.accepted()) {
                    Map<String, Object> rejected = new LinkedHashMap<>();
                    rejected.put("status", "REJECTED");
                    rejected.put("error", outcome.message());
                    rejected.put("revision", outcome.revision());
                    rejected.put("violations", outcome.violations());
                    sendJsonResponse(exchange, 400, rejected);
                    return;
                }

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("message", outcome.message());
                resp.put("revision", outcome.revision());
                resp.put("exportsSynced", outcome.exportsSynced());
                resp.put("exportsPending", outcome.exportsPending());
                resp.put("strategyUsed", outcome.strategyUsed());
                resp.put("changedAssignmentsCount", outcome.changedAssignmentsCount());
                resp.put("protections", outcome.protections());
                resp.put("history", editorService.getHistoryStatus());
                sendJsonResponse(exchange, 200, resp);
            } catch (ScheduleEditorService.ConcurrentEditException e) {
                sendConflict(exchange, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                sendBadRequest(exchange, e.getMessage());
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/repair/apply", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleRepairRejectHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (handleCorsPreflight(exchange)) return;
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange, "POST");
                return;
            }

            try {
                String body = readBody(exchange);
                @SuppressWarnings("unchecked")
                Map<String, Object> req = (body == null || body.isBlank()) ? Collections.emptyMap() : objectMapper.readValue(body, Map.class);
                String proposalId = req.get("proposalId") != null ? req.get("proposalId").toString() : null;
                ScheduleEditorService.RepairRejectOutcome out = editorService.rejectRepair(proposalId);

                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("status", "SUCCESS");
                resp.put("rejected", out.rejected());
                resp.put("proposalId", out.proposalId());
                resp.put("message", out.message());
                resp.put("revision", out.currentRevision());
                sendJsonResponse(exchange, 200, resp);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Error in /api/schedule/repair/reject", e);
                sendInternalError(exchange, e.getMessage());
            }
        }
    }

    private class ScheduleEditUndoHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleHistoryHttp(exchange, true);
        }
    }

    private class ScheduleEditRedoHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            handleHistoryHttp(exchange, false);
        }
    }

    private void handleHistoryHttp(HttpExchange exchange, boolean isUndo) throws IOException {
        if (handleCorsPreflight(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendMethodNotAllowed(exchange, "POST");
            return;
        }
        try {
            String body = readBody(exchange);
            Long expectedRev = null;
            if (body != null && !body.isBlank()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> req = objectMapper.readValue(body, Map.class);
                if (req.get("expectedRevision") instanceof Number n) {
                    expectedRev = n.longValue();
                }
            }
            ScheduleEditorService.HistoryActionOutcome out = isUndo
                    ? editorService.undoLastEdit(expectedRev)
                    : editorService.redoLastEdit(expectedRev);
            if (!out.accepted()) {
                sendBadRequest(exchange, out.message());
                return;
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("status", "SUCCESS");
            resp.put("action", out.action());
            resp.put("message", out.message());
            resp.put("appliedSummary", out.appliedSummary());
            resp.put("revision", out.revision());
            resp.put("exportsSynced", out.exportsSynced());
            resp.put("exportsPending", out.exportsPending());
            resp.put("history", out.history());
            resp.put("protections", out.protections());
            sendJsonResponse(exchange, 200, resp);
        } catch (ScheduleEditorService.ConcurrentEditException e) {
            sendConflict(exchange, e.getMessage());
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendBadRequest(exchange, e.getMessage());
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error in history action", e);
            sendInternalError(exchange, e.getMessage());
        }
    }

    // =========================================================================
    // HTTP Helpers
    // =========================================================================

    private boolean handleCorsPreflight(HttpExchange exchange) throws IOException {
        setCorsHeaders(exchange);
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return true;
        }
        return false;
    }

    private void setCorsHeaders(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Requested-With");
        exchange.getResponseHeaders().set("Access-Control-Expose-Headers", "Content-Disposition, Content-Type, Content-Length");
    }

    private void sendJsonResponse(HttpExchange exchange, int statusCode, Object data) throws IOException {
        setCorsHeaders(exchange);
        byte[] bytes = objectMapper.writeValueAsBytes(data);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void sendMethodNotAllowed(HttpExchange exchange, String allowedMethods) throws IOException {
        setCorsHeaders(exchange);
        Map<String, Object> err = Map.of(
                "status", "METHOD_NOT_ALLOWED",
                "error", "HTTP method " + exchange.getRequestMethod() + " is not permitted. Allowed: " + allowedMethods
        );
        sendJsonResponse(exchange, 405, err);
    }

    private void sendBadRequest(HttpExchange exchange, String message) throws IOException {
        setCorsHeaders(exchange);
        Map<String, Object> err = Map.of(
                "status", "BAD_REQUEST",
                "error", message != null ? message : "Bad request"
        );
        sendJsonResponse(exchange, 400, err);
    }

    private void sendConflict(HttpExchange exchange, String message) throws IOException {
        setCorsHeaders(exchange);
        Map<String, Object> err = Map.of(
                "status", "CONFLICT",
                "error", message != null ? message : "Conflict with active operation"
        );
        sendJsonResponse(exchange, 409, err);
    }

    private void sendInternalError(HttpExchange exchange, String message) throws IOException {
        setCorsHeaders(exchange);
        Map<String, Object> err = Map.of(
                "status", "INTERNAL_SERVER_ERROR",
                "error", message != null ? message : "Unknown error occurred"
        );
        sendJsonResponse(exchange, 500, err);
    }

    private String readBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
