package com.sies.timetable.service;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.reconciliation.ReconciliationReport;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.InputValidator;
import com.sies.timetable.validator.ScheduleValidator;

import java.util.*;

/**
 * Pure diagnostic service explaining solver outcomes, pre-solve feasibility failures,
 * hard-constraint bottlenecks, and OR-Tools assumption-core conflicts without mutating schedules.
 */
public class SolverDiagnosticsService {

    public record ConstraintDiagnosticItem(
            String constraintId,
            String constraintName,
            String severity, // ERROR, WARNING, INFO
            String affectedClass,
            String affectedTeacher,
            String affectedSubject,
            String affectedDayPeriod,
            String explanation,
            String suggestedAction,
            String source // PRE_SOLVE_VALIDATION, MODEL_VALIDATION, COMBINATORIAL_AUDIT, OR_TOOLS_ASSUMPTION_CORE, RECONCILIATION
    ) {}

    public record SolverDiagnosticsReport(
            String outcomeClassification, // OPTIMAL, FEASIBLE, INFEASIBLE, TIMEOUT, UNKNOWN, MODEL_INVALID, INVALID_INPUT, CANCELLED
            String jobStatus, // COMPLETED, FAILED, CANCELLED
            String summaryTitle,
            String summaryExplanation,
            double durationSeconds,
            List<ConstraintDiagnosticItem> diagnostics,
            List<InputValidator.ValidationCheckResult> inputValidationChecks,
            List<ReconciliationReport.DiscrepancyItem> reconciliationDiscrepancies,
            CpSatTimetableSolver.SolverTelemetry telemetry,
            List<String> assumptionCoreConstraints,
            String assumptionCoreNote,
            long timestampMs
    ) {}

    public static SolverDiagnosticsReport buildFromModelValidation(
            List<String> modelErrors,
            ManualTimetableModel.ValidationReport report,
            double durationSeconds
    ) {
        List<ConstraintDiagnosticItem> items = new ArrayList<>();
        if (modelErrors != null) {
            for (String err : modelErrors) {
                items.add(classifyModelError(err));
            }
        }
        if (report != null && report.warnings() != null) {
            for (String warn : report.warnings()) {
                items.add(new ConstraintDiagnosticItem(
                        "WORKLOAD", "Heavy Teacher Workload Advisory", "WARNING",
                        null, null, null, "Weekly",
                        warn,
                        "Review teacher allocation totals in School Setup -> Faculty & Allocations if generation struggles.",
                        "MODEL_VALIDATION"
                ));
            }
        }

        return new SolverDiagnosticsReport(
                "INVALID_INPUT",
                "FAILED",
                "Pre-Flight Configuration Validation Failed",
                items.isEmpty()
                        ? "One or more setup errors prevent running the timetable solver."
                        : items.size() + " blocking configuration error(s) were found before starting the solver.",
                durationSeconds,
                items,
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                Collections.emptyList(),
                null,
                System.currentTimeMillis()
        );
    }

    public static SolverDiagnosticsReport buildFromInputValidation(
            List<InputValidator.ValidationCheckResult> inputChecks,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            double durationSeconds
    ) {
        List<ConstraintDiagnosticItem> items = mapInputChecksToDiagnostics(inputChecks);
        List<ReconciliationReport.DiscrepancyItem> discrepancies =
                (recResult != null && recResult.report() != null)
                        ? recResult.report().getDiscrepancies()
                        : Collections.emptyList();

        long errorCount = items.stream().filter(i -> "ERROR".equals(i.severity())).count();
        return new SolverDiagnosticsReport(
                "INVALID_INPUT",
                "FAILED",
                "Pre-Solve Feasibility Check Failed",
                errorCount + " mathematical feasibility issue(s) prevent generating a valid schedule under active rules.",
                durationSeconds,
                items,
                inputChecks != null ? inputChecks : Collections.emptyList(),
                discrepancies,
                null,
                Collections.emptyList(),
                null,
                System.currentTimeMillis()
        );
    }

    public static SolverDiagnosticsReport buildSuccessDiagnostics(
            CpSatTimetableSolver.SolverResult solverResult,
            AllocationReconciler.ReconciliationResult recResult,
            ScheduleValidator.ScheduleValidationResult valResult,
            List<InputValidator.ValidationCheckResult> inputChecks,
            SchoolConfig config
    ) {
        List<ConstraintDiagnosticItem> items = new ArrayList<>();
        if (inputChecks != null) {
            for (InputValidator.ValidationCheckResult chk : inputChecks) {
                if ("WARNING".equalsIgnoreCase(chk.status()) || "DATA_DEFECT".equalsIgnoreCase(chk.status())) {
                    items.add(mapSingleInputCheck(chk));
                }
            }
        }
        if (valResult != null && !valResult.allHardConstraintsPassed()) {
            for (ScheduleValidator.ViolationDetail v : valResult.getHardViolations()) {
                items.add(new ConstraintDiagnosticItem(
                        v.constraintId(),
                        v.constraintName(),
                        "ERROR",
                        v.className(),
                        v.teacher(),
                        v.subject(),
                        formatDayPeriod(v.day(), v.period()),
                        v.reason(),
                        "Inspect rule configuration or manually adjust the affected slot in Timetable Studio.",
                        "POST_SOLVE_VALIDATION"
                ));
            }
        }

        CpSatTimetableSolver.SolverTelemetry telemetry = solverResult != null ? solverResult.telemetry() : null;
        String outcome = telemetry != null ? telemetry.outcomeClassification() : "FEASIBLE";
        double duration = solverResult != null ? solverResult.solveTimeSeconds() : 0.0;
        List<ReconciliationReport.DiscrepancyItem> discrepancies =
                (recResult != null && recResult.report() != null)
                        ? recResult.report().getDiscrepancies()
                        : Collections.emptyList();

        String title = "OPTIMAL".equals(outcome)
                ? "Optimal Timetable Generated"
                : "Feasible Timetable Generated";
        String explanation = "OPTIMAL".equals(outcome)
                ? String.format("CP-SAT satisfied all active hard constraints and proved global optimality over evaluated soft objectives in %.2fs.", duration)
                : String.format("CP-SAT satisfied all active hard constraints and produced a valid schedule in %.2fs.", duration);

        return new SolverDiagnosticsReport(
                outcome,
                "COMPLETED",
                title,
                explanation,
                duration,
                items,
                inputChecks != null ? inputChecks : Collections.emptyList(),
                discrepancies,
                telemetry,
                Collections.emptyList(),
                null,
                System.currentTimeMillis()
        );
    }

    public static SolverDiagnosticsReport buildFailureDiagnostics(
            String rawErrorMessage,
            String classification,
            CpSatTimetableSolver.SolverTelemetry telemetry,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config,
            List<InputValidator.ValidationCheckResult> inputChecks,
            double durationSeconds
    ) {
        String effectiveClass = (classification != null && !classification.isBlank()) ? classification : "UNKNOWN";
        List<ConstraintDiagnosticItem> items = new ArrayList<>();
        if (inputChecks != null) {
            for (InputValidator.ValidationCheckResult chk : inputChecks) {
                if (!"PASS".equalsIgnoreCase(chk.status())) {
                    items.add(mapSingleInputCheck(chk));
                }
            }
        }

        if (recResult != null && config != null) {
            items.addAll(auditCombinatorialBottlenecks(recResult, config));
        }

        List<String> coreConstraints = new ArrayList<>();
        String coreNote = null;

        if ("INFEASIBLE".equals(effectiveClass) && recResult != null && config != null) {
            CpSatTimetableSolver.InfeasibilityCoreResult coreRes =
                    CpSatTimetableSolver.diagnoseInfeasibilityWithAssumptions(recResult, config, 4.0);
            coreNote = coreRes.note();
            if (coreRes.analyzed()) {
                for (CpSatTimetableSolver.AssumptionDiagnosticEntry entry : coreRes.sufficientAssumptions()) {
                    String label = entry.constraintId() + " (" + entry.entityLabel() + ")";
                    if (!coreConstraints.contains(label)) {
                        coreConstraints.add(label);
                    }
                    items.add(new ConstraintDiagnosticItem(
                            entry.constraintId(),
                            entry.constraintName(),
                            "ERROR",
                            "CLASS".equals(entry.entityType()) ? entry.entityLabel() : null,
                            "TEACHER".equals(entry.entityType()) ? entry.entityLabel() : null,
                            null,
                            "RESOURCE".equals(entry.entityType()) ? entry.entityLabel() : "Weekly Schedule",
                            String.format("OR-Tools assumption tracking identified %s [%s] as part of a conflicting hard-constraint subset.",
                                    entry.constraintId(), entry.entityLabel()),
                            suggestFixForRule(entry.constraintId(), config),
                            "OR_TOOLS_ASSUMPTION_CORE"
                    ));
                }
                if (coreRes.sufficientAssumptions().isEmpty()) {
                    items.add(new ConstraintDiagnosticItem(
                            "H3/H4/H9",
                            "Mandatory Structural Constraints",
                            "ERROR",
                            null,
                            null,
                            null,
                            "All Days / Periods",
                            "Even with all optional hard rules relaxed, mandatory rules (H3 Class Capacity, H4 Teacher Clash, H9 Allotments) remain mutually unsatisfiable.",
                            "Verify teacher availability vs total periods and ensure no class/teacher pair is structurally over-constrained.",
                            "OR_TOOLS_ASSUMPTION_CORE"
                    ));
                }
            }
        }

        String jobStatus = "CANCELLED".equals(effectiveClass) ? "CANCELLED" : "FAILED";
        String title;
        String summaryExplanation;

        switch (effectiveClass) {
            case "CANCELLED" -> {
                title = "Timetable Generation Cancelled";
                summaryExplanation = "Optimization was stopped by the administrator before completion. Any previously generated timetable remains preserved.";
            }
            case "INFEASIBLE" -> {
                title = "No Feasible Schedule Exists Under Current Rules";
                summaryExplanation = "OR-Tools proved the active hard constraints (H1–H13) and allocations cannot be satisfied simultaneously."
                        + (coreConstraints.isEmpty()
                        ? " Inspect the conflicting constraints and bottleneck diagnostics below."
                        : " Conflicting rules identified in core: " + String.join(", ", coreConstraints) + ".");
            }
            case "TIMEOUT" -> {
                int limit = config != null ? config.getTimeLimitSeconds() : 60;
                title = "Solver Time Limit Reached (" + limit + "s)";
                summaryExplanation = String.format(
                        "OR-Tools could not find a feasible timetable within the %ds search budget (status: UNKNOWN after %.1fs). "
                                + "This typically indicates tight resource bottlenecks (Computer Lab, P.E. restrictions, or high teacher loads).",
                        limit, telemetry != null ? telemetry.phase1WallTimeSeconds() : durationSeconds
                );
            }
            case "MODEL_INVALID" -> {
                title = "Invalid Solver Model Configuration";
                summaryExplanation = "The generated CP-SAT constraint model failed OR-Tools structural validation. Check bell schedule periods and subject allocations.";
            }
            case "INVALID_INPUT" -> {
                title = "Invalid Input Data or Configuration";
                summaryExplanation = sanitizeErrorMessage(rawErrorMessage, "Input validation failed prior to running the solver.");
            }
            default -> {
                title = "Timetable Generation Did Not Complete";
                summaryExplanation = sanitizeErrorMessage(rawErrorMessage,
                        "The solver stopped without proving feasibility or infeasibility.");
            }
        }

        List<ReconciliationReport.DiscrepancyItem> discrepancies =
                (recResult != null && recResult.report() != null)
                        ? recResult.report().getDiscrepancies()
                        : Collections.emptyList();

        return new SolverDiagnosticsReport(
                effectiveClass,
                jobStatus,
                title,
                summaryExplanation,
                durationSeconds,
                deduplicateDiagnostics(items),
                inputChecks != null ? inputChecks : Collections.emptyList(),
                discrepancies,
                telemetry,
                coreConstraints,
                coreNote,
                System.currentTimeMillis()
        );
    }

    private static List<ConstraintDiagnosticItem> auditCombinatorialBottlenecks(
            AllocationReconciler.ReconciliationResult recResult,
            SchoolConfig config
    ) {
        List<ConstraintDiagnosticItem> bottlenecks = new ArrayList<>();
        int totalSlots = config.getTotalWeeklyPeriods();

        // Check H1 + H5 Period 1 Computer Lab contention
        if (config.isHardConstraintEnabled("H1") && config.isHardConstraintEnabled("H5")) {
            int maxLab = config.getH5MaxConcurrentLabClasses();
            int activeDays = 0;
            for (Day d : config.getDays()) {
                if (config.getDailyPeriods(d) > 0) activeDays++;
            }
            List<String> forcedP1CompClasses = new ArrayList<>();
            for (SchoolClass sc : recResult.classes()) {
                ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
                if (ctm != null && ctm.getClassTeacher() != null) {
                    Teacher ct = ctm.getClassTeacher();
                    List<TeachingAllocation> ctAllocs = recResult.allocations().stream()
                            .filter(a -> sc.equals(a.getSchoolClass()) && ct.equals(a.getTeacher()))
                            .toList();
                    int ctTotal = ctAllocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum();
                    if (ctTotal >= activeDays && activeDays > 0 && ctAllocs.stream().allMatch(TeachingAllocation::isComputer)) {
                        forcedP1CompClasses.add(sc.getDisplayName() + " (" + ct.getCode() + ")");
                    }
                }
            }
            if (forcedP1CompClasses.size() > maxLab) {
                bottlenecks.add(new ConstraintDiagnosticItem(
                        "H1+H5",
                        "Period 1 Computer Lab Contention",
                        "ERROR",
                        String.join(", ", forcedP1CompClasses),
                        null,
                        "COMPUTER",
                        "Period 1 (All Days)",
                        String.format("%d classes have Class Teachers teaching only Computer (%s), forcing %d simultaneous Period 1 lab sessions while H5 limits concurrent labs to %d.",
                                forcedP1CompClasses.size(), String.join(", ", forcedP1CompClasses), forcedP1CompClasses.size(), maxLab),
                        "Increase H5 concurrent lab capacity, assign a non-Computer subject to one of those Class Teachers, or disable H1.",
                        "COMBINATORIAL_AUDIT"
                ));
            }
        }

        // Check high lab pressure (>= 85% utilization)
        if (config.isHardConstraintEnabled("H5") && totalSlots > 0) {
            int compDemand = recResult.allocations().stream()
                    .filter(TeachingAllocation::isComputer)
                    .mapToInt(TeachingAllocation::getPeriodCount)
                    .sum();
            int labCap = totalSlots * Math.max(1, config.getH5MaxConcurrentLabClasses());
            if (compDemand > 0 && compDemand <= labCap && (compDemand * 100.0 / labCap) >= 85.0) {
                bottlenecks.add(new ConstraintDiagnosticItem(
                        "H5",
                        "Near-Saturation Computer Lab Utilization",
                        "WARNING",
                        null,
                        null,
                        "COMPUTER",
                        "Computer Lab (" + compDemand + "/" + labCap + " slots)",
                        String.format("Computer Lab demand is %d / %d available slots (%.1f%% utilization), leaving minimal scheduling slack when combined with H4/H10.",
                                compDemand, labCap, (compDemand * 100.0 / labCap)),
                        "Consider reducing Computer periods, increasing H5 concurrent lab classes, or disabling H10 if search stalls.",
                        "COMBINATORIAL_AUDIT"
                ));
            }
        }

        return bottlenecks;
    }

    private static List<ConstraintDiagnosticItem> mapInputChecksToDiagnostics(List<InputValidator.ValidationCheckResult> inputChecks) {
        List<ConstraintDiagnosticItem> items = new ArrayList<>();
        if (inputChecks == null) return items;
        for (InputValidator.ValidationCheckResult chk : inputChecks) {
            if (!"PASS".equalsIgnoreCase(chk.status())) {
                items.add(mapSingleInputCheck(chk));
            }
        }
        return items;
    }

    private static ConstraintDiagnosticItem mapSingleInputCheck(InputValidator.ValidationCheckResult chk) {
        String severity = switch (chk.status().toUpperCase()) {
            case "FAIL" -> "ERROR";
            case "WARNING", "DATA_DEFECT" -> "WARNING";
            default -> "INFO";
        };
        String cat = chk.category() != null ? chk.category() : "INPUT";
        String ruleId = extractRuleId(cat);
        String affectedClass = cat.contains("Class") || cat.contains("H3") || cat.contains("H8") || cat.contains("H10") || cat.contains("PE_Slot")
                ? chk.targetEntity() : null;
        String affectedTeacher = cat.contains("Teacher") || cat.contains("H2") || cat.contains("H1_")
                ? chk.targetEntity() : null;
        String affectedSubject = cat.contains("Computer") || cat.contains("H5")
                ? "COMPUTER"
                : (cat.contains("PE") || cat.contains("H6") || cat.contains("H7") ? "P.E." : null);

        return new ConstraintDiagnosticItem(
                ruleId,
                humanizeCategory(cat),
                severity,
                affectedClass,
                affectedTeacher,
                affectedSubject,
                chk.role(),
                chk.issueExplanation(),
                suggestFixForCategory(cat),
                "PRE_SOLVE_VALIDATION"
        );
    }

    private static ConstraintDiagnosticItem classifyModelError(String err) {
        String lower = err != null ? err.toLowerCase() : "";
        String ruleId = "INPUT";
        String name = "Configuration Validation Error";
        String action = "Review School Setup and Timetable Rules to resolve this conflict.";
        if (lower.contains("recess") || lower.contains("period")) {
            ruleId = "BELL";
            name = "Bell Schedule / Period Configuration";
            action = "Adjust daily periods or recess placement in Timetable Rules -> Bell Schedule.";
        } else if (lower.contains("class teacher")) {
            ruleId = "H1";
            name = "Duplicate Class Teacher Assignment";
            action = "Ensure each class has at most one designated Class Teacher in School Setup -> Faculty.";
        } else if (lower.contains("workload")) {
            ruleId = "H4";
            name = "Teacher Weekly Workload Exceeds Capacity";
            action = "Reduce allocations for the overloaded teacher or add instructional periods.";
        } else if (lower.contains("subject periods assigned")) {
            ruleId = "H3/H9";
            name = "Class Weekly Period Allotment Mismatch";
            action = "Adjust subject periods for the class in School Setup -> Allocations so total equals weekly required periods.";
        }
        return new ConstraintDiagnosticItem(
                ruleId, name, "ERROR", null, null, null, "Pre-Flight Check",
                err, action, "MODEL_VALIDATION"
        );
    }

    private static String extractRuleId(String cat) {
        if (cat.startsWith("H1_H6")) return "H1+H6";
        if (cat.startsWith("H6_H7")) return "H6/H7";
        if (cat.startsWith("H13")) return "H13";
        if (cat.startsWith("H12")) return "H12";
        if (cat.startsWith("H11")) return "H11";
        if (cat.startsWith("H10")) return "H10";
        if (cat.startsWith("S7")) return "S7";
        if (cat.startsWith("H1")) return "H1";
        if (cat.startsWith("H2")) return "H2";
        if (cat.startsWith("H3")) return "H3";
        if (cat.startsWith("H5")) return "H5";
        if (cat.startsWith("H8")) return "H8";
        if (cat.startsWith("H9")) return "H9";
        if (cat.contains("Teacher_Workload")) return "H4";
        if (cat.contains("DATA_QUALITY")) return "H1";
        return "INPUT";
    }

    private static String humanizeCategory(String cat) {
        return switch (cat) {
            case "H3_Class_Capacity_Check" -> "Class Weekly Period Capacity (H3)";
            case "H9_Grand_Total_Capacity_Match" -> "School-Wide Allotment Total (H9)";
            case "Teacher_Workload_Capacity" -> "Teacher Weekly Workload Capacity (H4)";
            case "H2_Continuous_Lecture_Capacity" -> "Teacher Continuous Lecture Ceiling (H2)";
            case "H5_Computer_Lab_Feasibility" -> "Computer Lab Slot Capacity (H5)";
            case "H1_Class_Teacher_Contention" -> "Class Teacher Period 1 Contention (H1)";
            case "H1_H6_Period1_Conflict" -> "Class Teacher vs P.E. Period 1 Conflict (H1+H6)";
            case "H6_H7_PE_Slot_Capacity" -> "Class P.E. Eligible Slot Capacity (H6/H7)";
            case "H6_H7_PE_Teacher_Capacity" -> "P.E. Teacher Eligible Slot Capacity (H6/H7)";
            case "H8_Daily_Activity_Capacity" -> "Daily Activity Period Budget (H8)";
            case "H10_PE_Computer_Partition_Capacity" -> "P.E. & Computer Partition Budget (H10)";
            case "H11_Recess_Separation_Capacity" -> "Repeated Subject Recess Separation Budget (H11)";
            case "H12_Daily_Theory_Distribution_Capacity" -> "Daily Theory Subject Distribution Limit (H12)";
            case "H13_Activity_No_Divisions" -> "Synchronized Activity Participating Divisions (H13)";
            case "H13_Activity_Window_Capacity" -> "Synchronized Activity Eligible Slot Window (H13)";
            case "H13_Activity_Unknown_Instructor" -> "Synchronized Activity Instructor Missing (H13)";
            case "H13_Activity_Facility_Capacity" -> "Synchronized Activity Facility Capacity (H13)";
            case "H13_Activity_Instructor_Capacity" -> "Synchronized Activity Instructor Capacity (H13)";
            case "H13_Activity_Allocation_Mismatch" -> "Synchronized Activity Allocation Mismatch (H13)";
            case "S7_Same_Subject_Adjacency_Capacity" -> "Non-Consecutive Subject Slot Budget (S7 Hard)";
            case "DATA_QUALITY_ISSUE" -> "Unassigned Class Teacher Data Notice";
            default -> cat.replace('_', ' ');
        };
    }

    private static String suggestFixForCategory(String cat) {
        return switch (cat) {
            case "H3_Class_Capacity_Check", "H9_Grand_Total_Capacity_Match" ->
                    "Ensure each class's subject allocations sum to the configured weekly required periods in School Setup -> Allocations.";
            case "Teacher_Workload_Capacity" ->
                    "Reassign some classes from the overloaded teacher in School Setup -> Allocations.";
            case "H2_Continuous_Lecture_Capacity" ->
                    "Increase H2 max continuous lectures in Timetable Rules, enable recess breaks, or reduce the teacher's weekly load.";
            case "H5_Computer_Lab_Feasibility" ->
                    "Increase H5 concurrent lab capacity, disable H5, or reduce weekly Computer periods.";
            case "H1_Class_Teacher_Contention" ->
                    "Assign distinct Class Teachers per division or disable H1 in Timetable Rules.";
            case "H1_H6_Period1_Conflict" ->
                    "Assign a non-P.E. subject to this Class Teacher, or disable H1 or H6 in Timetable Rules.";
            case "H6_H7_PE_Slot_Capacity", "H6_H7_PE_Teacher_Capacity" ->
                    "Reduce P.E. allocations, split P.E. across multiple teachers, or relax H6/H7 in Timetable Rules.";
            case "H8_Daily_Activity_Capacity" ->
                    "Increase H8 max daily activity periods in Timetable Rules or reduce activity subject counts.";
            case "H10_PE_Computer_Partition_Capacity" ->
                    "Enable recess on all active days with P.E./Computer, or disable H10 in Timetable Rules.";
            case "H11_Recess_Separation_Capacity" ->
                    "Enable recess on active days (Timetable Rules → Bell Schedule) so repeated daily lectures can be placed in separate pre-recess and post-recess sessions, or adjust weekly lecture counts.";
            case "H12_Daily_Theory_Distribution_Capacity" ->
                    "Adjust the subject's weekly theory lectures or active working days (H12 caps 1–5/week at 1/day and 6+/week at 2/day).";
            case "H13_Activity_No_Divisions", "H13_Activity_Window_Capacity", "H13_Activity_Unknown_Instructor", "H13_Activity_Facility_Capacity", "H13_Activity_Instructor_Capacity", "H13_Activity_Allocation_Mismatch" ->
                    "Review the activity's participating divisions, eligible days/periods, instructor code, or facility allocation in Rules -> Synchronized Activities.";
            case "S7_Same_Subject_Adjacency_Capacity" ->
                    "Switch S7 (Same-Subject Consecutive Periods) from HARD to SOFT/OFF, or reduce the subject's weekly periods.";
            case "DATA_QUALITY_ISSUE" ->
                    "Optional: assign a Class Teacher with teaching periods in this division in School Setup -> Faculty.";
            default -> "Inspect allocations and active constraints in School Setup and Timetable Rules.";
        };
    }

    private static String suggestFixForRule(String ruleId, SchoolConfig config) {
        return switch (ruleId) {
            case "H1" -> "Check Class Teacher Period 1 contention across classes or disable H1 in Timetable Rules.";
            case "H2" -> "Increase H2 continuous lecture limit (currently " + (config != null ? config.getH2MaxContinuousLectures() : 2) + ") or rebalance heavy teacher loads.";
            case "H5" -> "Increase H5 concurrent Computer Lab limit (currently " + (config != null ? config.getH5MaxConcurrentLabClasses() : 1) + ") or disable H5.";
            case "H6" -> "Change or disable H6 P.E. prohibited period (currently Period " + (config != null ? config.getH6ProhibitedPeriod() : 1) + ").";
            case "H7" -> "Disable H7 post-recess P.E. prohibition if P.E. slots are overly restricted.";
            case "H8" -> "Increase H8 daily activity period cap (currently " + (config != null ? config.getH8MaxActivityPeriodsPerDay() : 2) + ") or reduce activity periods.";
            case "H10" -> "Disable H10 P.E./Computer recess partition or ensure recess is enabled on days with both subjects.";
            case "H11" -> "Enable recess on active days so repeated daily lectures can be separated into pre-recess and post-recess sessions.";
            case "H12" -> "Check weekly theory lecture counts against daily caps (1-5/week -> max 1/day, 6+/week -> max 2/day) or disable H12.";
            case "H13" -> "Check synchronized activity eligible days/start periods, instructor/facility availability, and participating divisions.";
            case "S7" -> "Switch S7 (Same-Subject Consecutive Periods) from HARD to SOFT or OFF in Timetable Rules.";
            default -> "Review allocations and active hard rules in School Setup and Timetable Rules.";
        };
    }

    private static List<ConstraintDiagnosticItem> deduplicateDiagnostics(List<ConstraintDiagnosticItem> raw) {
        Map<String, ConstraintDiagnosticItem> seen = new LinkedHashMap<>();
        for (ConstraintDiagnosticItem item : raw) {
            String key = String.join("|",
                    nullToEmpty(item.constraintId()),
                    nullToEmpty(item.affectedClass()),
                    nullToEmpty(item.affectedTeacher()),
                    nullToEmpty(item.source()),
                    nullToEmpty(item.explanation())
            );
            seen.putIfAbsent(key, item);
        }
        return new ArrayList<>(seen.values());
    }

    private static String formatDayPeriod(String day, String period) {
        String d = day != null ? day.trim() : "";
        String p = period != null ? period.trim() : "";
        if (!d.isEmpty() && !p.isEmpty()) return d + " • Period " + p;
        return !d.isEmpty() ? d : p;
    }

    private static String sanitizeErrorMessage(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String clean = raw.replaceAll("(?m)^\\s*at\\s+.*$", "").trim();
        if (clean.length() > 400) {
            clean = clean.substring(0, 400) + "...";
        }
        return clean.isEmpty() ? fallback : clean;
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }
}
