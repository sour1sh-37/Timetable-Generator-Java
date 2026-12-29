package com.sies.timetable.validator;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

/**
 * Pre-solve feasibility validator that dynamically verifies scheduling axioms (H3 class capacity,
 * H9 total allotments, teacher capacities, lab availability, class teacher coverage,
 * H1 Period 1 contention, H2 continuous lecture ceilings, H6/H7 PE slot budgets,
 * H8 daily activity caps, and H10 PE/Computer partition feasibility).
 */
public class InputValidator {

    public record ValidationCheckResult(
            String category,
            String targetEntity,
            String role,
            String status, // PASS, WARNING, DATA_DEFECT, FAIL
            String expected,
            String actual,
            String issueExplanation
    ) {}

    public static List<ValidationCheckResult> validate(AllocationReconciler.ReconciliationResult recResult, SchoolConfig config) {
        List<ValidationCheckResult> checks = new ArrayList<>();

        if (recResult == null || config == null) {
            checks.add(new ValidationCheckResult(
                    "Invalid_Input_Model", "Configuration", "System", "FAIL",
                    "Valid model & reconciliation result", "Null input",
                    "Input model or reconciliation result is missing."
            ));
            return checks;
        }

        if (recResult.classes() == null || recResult.classes().isEmpty()) {
            checks.add(new ValidationCheckResult(
                    "Missing_Classes", "School Structure", "Configuration", "FAIL",
                    ">= 1 Class Division", "0 Classes",
                    "No class divisions are configured. Add at least one standard and division in School Setup."
            ));
            return checks;
        }

        int totalWeeklySlots = config.getTotalWeeklyPeriods();
        int weeklyRequired = config.getWeeklyRequiredPeriodsPerClass();
        if (totalWeeklySlots <= 0) {
            checks.add(new ValidationCheckResult(
                    "Invalid_Period_Configuration", "Bell Schedule", "Schedule Structure", "FAIL",
                    ">= 1 Weekly Slot", totalWeeklySlots + " Slots",
                    "Configured bell schedule provides 0 instructional periods across active days."
            ));
        }

        // Check invalid allocation entries (null teacher/subject or non-positive period count)
        for (TeachingAllocation alloc : recResult.allocations()) {
            if (alloc.getTeacher() == null || alloc.getSubject() == null || alloc.getSchoolClass() == null) {
                checks.add(new ValidationCheckResult(
                        "Invalid_Allocation_Reference",
                        alloc.getSchoolClass() != null ? alloc.getSchoolClass().getDisplayName() : "Unknown Class",
                        "Teaching Allocation",
                        "FAIL",
                        "Valid Class, Subject, and Teacher",
                        "Incomplete allocation #" + alloc.getId(),
                        "An allocation entry is missing a valid class, subject, or teacher reference."
                ));
            } else if (alloc.getPeriodCount() <= 0 || alloc.getPeriodCount() > totalWeeklySlots) {
                checks.add(new ValidationCheckResult(
                        "Invalid_Allocation_Periods",
                        alloc.getSchoolClass().getDisplayName() + " • " + alloc.getSubject().getNormalizedName(),
                        "Teaching Allocation",
                        "FAIL",
                        "1.." + totalWeeklySlots + " Periods",
                        alloc.getPeriodCount() + " Periods",
                        String.format("Subject %s in %s requests %d weekly periods, outside valid weekly bounds (1..%d).",
                                alloc.getSubject().getNormalizedName(), alloc.getSchoolClass().getDisplayName(),
                                alloc.getPeriodCount(), totalWeeklySlots)
                ));
            }
        }

        // 1. Dynamic validation: Each class must have required periods (regular + mandatory sync activities) and Available >= Required
        int totalSyncSchoolPeriods = 0;
        for (SchoolClass sc : recResult.classes()) {
            int syncPeriods = config.getTotalSynchronizedPeriodsForClass(sc);
            totalSyncSchoolPeriods += syncPeriods;
            int classPeriodSum = recResult.allocations().stream()
                    .filter(a -> sc.equals(a.getSchoolClass()))
                    .mapToInt(TeachingAllocation::getPeriodCount)
                    .sum() + syncPeriods;

            if (classPeriodSum == weeklyRequired && totalWeeklySlots >= weeklyRequired) {
                String note = (totalWeeklySlots > weeklyRequired) ?
                        String.format("Class requirement (%d incl. %d sync activity periods) satisfied (%d available, %d spare slots).", weeklyRequired, syncPeriods, totalWeeklySlots, totalWeeklySlots - weeklyRequired) :
                        String.format("Class requirement (%d incl. %d sync activity periods) exactly matches weekly slot capacity (%d slots).", weeklyRequired, syncPeriods, totalWeeklySlots);
                checks.add(new ValidationCheckResult(
                        "H3_Class_Capacity_Check",
                        sc.getDisplayName(),
                        "Class Division",
                        "PASS",
                        weeklyRequired + " Periods",
                        classPeriodSum + " Periods",
                        note
                ));
            } else if (totalWeeklySlots < weeklyRequired) {
                checks.add(new ValidationCheckResult(
                        "H3_Class_Capacity_Check",
                        sc.getDisplayName(),
                        "Class Division",
                        "FAIL",
                        ">= " + weeklyRequired + " Available Periods",
                        totalWeeklySlots + " Available Periods",
                        String.format("Available weekly slots (%d) is insufficient for required class periods (%d).", totalWeeklySlots, weeklyRequired)
                ));
            } else {
                checks.add(new ValidationCheckResult(
                        "H3_Class_Capacity_Check",
                        sc.getDisplayName(),
                        "Class Division",
                        "FAIL",
                        weeklyRequired + " Periods",
                        classPeriodSum + " Periods",
                        String.format("Class requirement (%d incl. %d sync activity periods) does not equal configured required periods (%d).", classPeriodSum, syncPeriods, weeklyRequired)
                ));
            }
        }

        // 2. Dynamic validation of H9 assumption: Total periods across all classes
        int totalExpectedSchoolPeriods = recResult.classes().size() * weeklyRequired;
        int actualTotalPeriods = recResult.allocations().stream().mapToInt(TeachingAllocation::getPeriodCount).sum() + totalSyncSchoolPeriods;

        if (actualTotalPeriods == totalExpectedSchoolPeriods) {
            checks.add(new ValidationCheckResult(
                    "H9_Grand_Total_Capacity_Match",
                    "ALL " + recResult.classes().size() + " CLASSES",
                    "Entire School",
                    "PASS",
                    totalExpectedSchoolPeriods + " Slots",
                    actualTotalPeriods + " Slots",
                    String.format("Total school requirement exactly equals total class requirements (%d classes × %d slots = %d).",
                            recResult.classes().size(), weeklyRequired, totalExpectedSchoolPeriods)
            ));
        } else {
            checks.add(new ValidationCheckResult(
                    "H9_Grand_Total_Capacity_Match",
                    "ALL " + recResult.classes().size() + " CLASSES",
                    "Entire School",
                    "FAIL",
                    totalExpectedSchoolPeriods + " Slots",
                    actualTotalPeriods + " Slots",
                    String.format("Total allocated periods (%d) does not equal expected school requirement (%d).",
                            actualTotalPeriods, totalExpectedSchoolPeriods)
            ));
        }

        // 3. Teacher capacity & H2 continuous lecture ceiling validation
        boolean h2Enabled = config.isHardConstraintEnabled("H2");
        int baseMaxCont = config.getH2MaxContinuousLectures();

        for (Teacher t : recResult.teachers()) {
            int teacherAllocatedPeriods = recResult.allocations().stream()
                    .filter(a -> t.equals(a.getTeacher()))
                    .mapToInt(TeachingAllocation::getPeriodCount)
                    .sum();

            if (teacherAllocatedPeriods > totalWeeklySlots) {
                checks.add(new ValidationCheckResult(
                        "Teacher_Workload_Capacity",
                        t.getFullName() + " (" + t.getCode() + ")",
                        "Teaching Faculty",
                        "FAIL",
                        "<= " + totalWeeklySlots + " Periods",
                        teacherAllocatedPeriods + " Periods",
                        "Teacher workload exceeds the absolute total weekly slots (" + totalWeeklySlots + ")."
                ));
            } else if (teacherAllocatedPeriods >= 33) {
                checks.add(new ValidationCheckResult(
                        "Teacher_Workload_Capacity",
                        t.getFullName() + " (" + t.getCode() + ")",
                        "Teaching Faculty",
                        "WARNING",
                        "<= 30 Periods typical",
                        teacherAllocatedPeriods + " Periods",
                        String.format("Teacher has a heavy teaching load (%d / %d periods). Solver optimizes continuous limits.",
                                teacherAllocatedPeriods, totalWeeklySlots)
                ));
            } else {
                checks.add(new ValidationCheckResult(
                        "Teacher_Workload_Capacity",
                        t.getFullName() + " (" + t.getCode() + ")",
                        "Teaching Faculty",
                        "PASS",
                        "<= " + totalWeeklySlots + " Periods",
                        teacherAllocatedPeriods + " Periods",
                        "Teacher workload is feasible and within weekly scheduling bounds."
                ));
            }

            if (h2Enabled && teacherAllocatedPeriods > 0) {
                int effMaxCont = (t.getTotalWorkload() <= 30) ? baseMaxCont : Math.max(baseMaxCont, baseMaxCont + 1);
                int h2Ceiling = computeWeeklyMaxUnderH2(config, effMaxCont);
                if (teacherAllocatedPeriods > h2Ceiling) {
                    checks.add(new ValidationCheckResult(
                            "H2_Continuous_Lecture_Capacity",
                            t.getFullName() + " (" + t.getCode() + ")",
                            "Teaching Faculty",
                            "FAIL",
                            "<= " + h2Ceiling + " Periods under H2 (max " + effMaxCont + " consecutive)",
                            teacherAllocatedPeriods + " Periods",
                            String.format("Teacher %s is assigned %d periods/week, exceeding the mathematical maximum of %d periods possible when limiting continuous sessions to %d period(s) before/after recess.",
                                    t.getCode(), teacherAllocatedPeriods, h2Ceiling, effMaxCont)
                    ));
                }
            }
        }

        // 4. Computer Lab Demand Validation (H5 feasibility)
        int totalComputerPeriods = recResult.allocations().stream()
                .filter(TeachingAllocation::isComputer)
                .mapToInt(TeachingAllocation::getPeriodCount)
                .sum();

        boolean h5Enabled = config.isHardConstraintEnabled("H5");
        int labMultiplier = Math.max(1, config.getH5MaxConcurrentLabClasses());
        int totalLabCapacity = totalWeeklySlots * labMultiplier;

        if (!h5Enabled) {
            checks.add(new ValidationCheckResult(
                    "H5_Computer_Lab_Feasibility",
                    "Computer Lab",
                    "Shared Resource",
                    "PASS",
                    "DISABLED",
                    totalComputerPeriods + " Slots",
                    "H5 Computer Lab exclusivity is disabled by administrator. Multiple concurrent computer classes are permitted."
            ));
        } else if (totalComputerPeriods <= totalLabCapacity) {
            checks.add(new ValidationCheckResult(
                    "H5_Computer_Lab_Feasibility",
                    "Computer Lab",
                    "Shared Resource",
                    "PASS",
                    "<= " + totalLabCapacity + " Slots",
                    totalComputerPeriods + " Slots",
                    String.format("Total Computer demand (%d slots) fits within lab capacity (%d slots across %d lab(s), %.1f%% utilization).",
                            totalComputerPeriods, totalLabCapacity, labMultiplier,
                            totalLabCapacity > 0 ? (totalComputerPeriods * 100.0 / totalLabCapacity) : 0.0)
            ));
        } else {
            checks.add(new ValidationCheckResult(
                    "H5_Computer_Lab_Feasibility",
                    "Computer Lab",
                    "Shared Resource",
                    "FAIL",
                    "<= " + totalLabCapacity + " Slots",
                    totalComputerPeriods + " Slots",
                    String.format("Total Computer demand (%d slots) exceeds total lab capacity (%d slots across %d lab(s)).",
                            totalComputerPeriods, totalLabCapacity, labMultiplier)
            ));
        }

        // 5. Class Teacher First Period Feasibility (H1 audit, contention & H6 conflict detection)
        boolean h1Enabled = config.isHardConstraintEnabled("H1");
        boolean h6Enabled = config.isHardConstraintEnabled("H6");
        int h6Prohibited = config.getH6ProhibitedPeriod();
        int activeDaysWithP1 = 0;
        for (Day d : config.getDays()) {
            if (config.getDailyPeriods(d) > 0) {
                activeDaysWithP1++;
            }
        }

        Map<Teacher, Integer> requiredP1SlotsByTeacher = new LinkedHashMap<>();
        Map<Teacher, List<String>> ctClassesByTeacher = new LinkedHashMap<>();

        for (SchoolClass sc : recResult.classes()) {
            ClassTeacherMapping ctm = recResult.classTeacherMappings().get(sc);
            if (ctm == null || ctm.getClassTeacher() == null) {
                checks.add(new ValidationCheckResult(
                        "DATA_QUALITY_ISSUE",
                        "Unassigned (" + sc.getDisplayName() + ")",
                        "Class Teacher for " + sc.getDisplayName(),
                        "DATA_DEFECT",
                        "Assigned Teaching Allocation",
                        "0 Periods (Unallocated)",
                        "No allocated teacher is assigned as Class Teacher for " + sc.getDisplayName() + " in the current allotment data. Period 1 will be scheduled among allocated subject teachers."
                ));
            } else {
                Teacher ct = ctm.getClassTeacher();
                List<TeachingAllocation> ctAllocs = recResult.allocations().stream()
                        .filter(a -> sc.equals(a.getSchoolClass()) && ct.equals(a.getTeacher()))
                        .toList();
                int ctPeriodsInClass = ctAllocs.stream().mapToInt(TeachingAllocation::getPeriodCount).sum();

                if (ctPeriodsInClass >= activeDaysWithP1 && activeDaysWithP1 > 0) {
                    checks.add(new ValidationCheckResult(
                            "H1_Class_Teacher_Presence",
                            ct.getFullName() + " (" + ct.getCode() + ")",
                            "Class Teacher for " + sc.getDisplayName(),
                            "PASS",
                            "Full " + activeDaysWithP1 + "-day coverage (" + activeDaysWithP1 + " periods)",
                            ctPeriodsInClass + " Periods in class",
                            "Class teacher " + ct.getCode() + " has sufficient allocation to cover all " + activeDaysWithP1 + " Period 1 slots."
                    ));
                } else {
                    checks.add(new ValidationCheckResult(
                            "H1_Class_Teacher_Presence",
                            ct.getFullName() + " (" + ct.getCode() + ")",
                            "Class Teacher for " + sc.getDisplayName(),
                            "PASS",
                            "Partial " + ctPeriodsInClass + "-day coverage",
                            ctPeriodsInClass + " Periods in class",
                            "Class teacher " + ct.getCode() + " covers " + ctPeriodsInClass + " Period 1 slots (all allocated teaching periods)."
                    ));
                }

                if (h1Enabled && ctPeriodsInClass > 0) {
                    int reqP1 = Math.min(activeDaysWithP1, ctPeriodsInClass);
                    requiredP1SlotsByTeacher.merge(ct, reqP1, Integer::sum);
                    ctClassesByTeacher.computeIfAbsent(ct, k -> new ArrayList<>()).add(sc.getDisplayName());

                    if (h6Enabled && h6Prohibited == 1) {
                        boolean allCtArePE = ctAllocs.stream().allMatch(TeachingAllocation::isPhysicalEducation);
                        if (allCtArePE) {
                            checks.add(new ValidationCheckResult(
                                    "H1_H6_Period1_Conflict",
                                    sc.getDisplayName() + " • " + ct.getFullName() + " (" + ct.getCode() + ")",
                                    "Class Teacher / P.E.",
                                    "FAIL",
                                    "Non-P.E. allocation for Class Teacher or disable H1/H6",
                                    "Only P.E. (" + ctPeriodsInClass + " periods) allocated to Class Teacher",
                                    String.format("Class %s Class Teacher %s only teaches P.E. in %s: H1 requires Period 1, while H6 prohibits P.E. in Period 1.",
                                            sc.getDisplayName(), ct.getCode(), sc.getDisplayName())
                            ));
                        }
                    }
                }
            }
        }

        if (h1Enabled) {
            for (Map.Entry<Teacher, Integer> e : requiredP1SlotsByTeacher.entrySet()) {
                if (e.getValue() > activeDaysWithP1) {
                    Teacher ct = e.getKey();
                    List<String> clsList = ctClassesByTeacher.getOrDefault(ct, Collections.emptyList());
                    checks.add(new ValidationCheckResult(
                            "H1_Class_Teacher_Contention",
                            ct.getFullName() + " (" + ct.getCode() + ")",
                            "Class Teacher (" + String.join(", ", clsList) + ")",
                            "FAIL",
                            "<= " + activeDaysWithP1 + " Period 1 slots/week",
                            e.getValue() + " Period 1 slots required",
                            String.format("Teacher %s is designated Class Teacher for multiple classes (%s) requiring %d Period 1 slots total across only %d active school days (violates H1 + H4).",
                                    ct.getCode(), String.join(", ", clsList), e.getValue(), activeDaysWithP1)
                    ));
                }
            }
        }

        // 6. H6 / H7 / H8 / H10 Class & PE Slot Capacity Checks
        boolean h7Enabled = config.isHardConstraintEnabled("H7");
        boolean h8Enabled = config.isHardConstraintEnabled("H8");
        boolean h10Enabled = config.isHardConstraintEnabled("H10");
        int maxAct = config.getH8MaxActivityPeriodsPerDay();

        int legalPESlotsPerWeek = computeLegalPESlotsInWeek(config, h6Enabled ? h6Prohibited : -1, h7Enabled);
        int maxActivitySlotsPerWeek = computeMaxActivitySlotsInWeek(config, maxAct);
        int maxPePlusCompUnderH10 = computeMaxPePlusCompUnderH10(config);

        Map<Teacher, Integer> peLoadByTeacher = new LinkedHashMap<>();

        for (SchoolClass sc : recResult.classes()) {
            List<TeachingAllocation> cAllocs = recResult.allocations().stream()
                    .filter(a -> sc.equals(a.getSchoolClass()))
                    .toList();

            int pePeriods = cAllocs.stream().filter(TeachingAllocation::isPhysicalEducation).mapToInt(TeachingAllocation::getPeriodCount).sum();
            int compPeriods = cAllocs.stream().filter(TeachingAllocation::isComputer).mapToInt(TeachingAllocation::getPeriodCount).sum();
            int actPeriods = cAllocs.stream().filter(TeachingAllocation::isActivity).mapToInt(TeachingAllocation::getPeriodCount).sum();

            for (TeachingAllocation a : cAllocs) {
                if (a.isPhysicalEducation() && a.getTeacher() != null) {
                    peLoadByTeacher.merge(a.getTeacher(), a.getPeriodCount(), Integer::sum);
                }
            }

            if ((h6Enabled || h7Enabled) && pePeriods > legalPESlotsPerWeek) {
                checks.add(new ValidationCheckResult(
                        "H6_H7_PE_Slot_Capacity",
                        sc.getDisplayName(),
                        "Class P.E. Budget",
                        "FAIL",
                        "<= " + legalPESlotsPerWeek + " eligible P.E. slots/week",
                        pePeriods + " P.E. periods",
                        String.format("Class %s requires %d P.E. periods, exceeding the %d eligible slots remaining after H6/H7 restrictions.",
                                sc.getDisplayName(), pePeriods, legalPESlotsPerWeek)
                ));
            }

            if (h8Enabled && actPeriods > maxActivitySlotsPerWeek) {
                checks.add(new ValidationCheckResult(
                        "H8_Daily_Activity_Capacity",
                        sc.getDisplayName(),
                        "Class Activity Budget",
                        "FAIL",
                        "<= " + maxActivitySlotsPerWeek + " activity periods/week (max " + maxAct + "/day)",
                        actPeriods + " Activity periods",
                        String.format("Class %s has %d activity periods, exceeding maximum weekly capacity of %d under H8 (max %d/day).",
                                sc.getDisplayName(), actPeriods, maxActivitySlotsPerWeek, maxAct)
                ));
            }

            if (h10Enabled && pePeriods > 0 && compPeriods > 0 && (pePeriods + compPeriods) > maxPePlusCompUnderH10) {
                checks.add(new ValidationCheckResult(
                        "H10_PE_Computer_Partition_Capacity",
                        sc.getDisplayName(),
                        "P.E. & Computer Partition",
                        "FAIL",
                        "<= " + maxPePlusCompUnderH10 + " combined P.E. + Computer periods",
                        (pePeriods + compPeriods) + " combined (" + pePeriods + " P.E. + " + compPeriods + " Comp)",
                        String.format("Class %s has %d P.E. + %d Computer periods, exceeding the %d slots possible under H10 recess partitioning (max 2 on recess days, 1 on non-recess days).",
                                sc.getDisplayName(), pePeriods, compPeriods, maxPePlusCompUnderH10)
                ));
            }

            // H11 & S7 (HARD) weekly capacity per non-lab subject
            boolean h11Enabled = config.isHardConstraintEnabled("H11");
            boolean s7Hard = config.isSameSubjectConsecutiveHard();
            if (h11Enabled || s7Hard) {
                Map<String, Integer> regSubjTotals = new LinkedHashMap<>();
                for (TeachingAllocation a : cAllocs) {
                    if (a.getSubject() == null || config.isPracticalOrLab(a.getSubject())) continue;
                    String key = a.getSubject().getNormalizedName().toUpperCase().trim();
                    regSubjTotals.merge(key, a.getPeriodCount(), Integer::sum);
                }
                int maxH11 = computeMaxRegularSubjectUnderH11(config);
                int maxS7 = computeMaxRegularSubjectUnderS7Hard(config);
                for (Map.Entry<String, Integer> e : regSubjTotals.entrySet()) {
                    if (h11Enabled && e.getValue() > maxH11) {
                        checks.add(new ValidationCheckResult(
                                "H11_Recess_Separation_Capacity",
                                sc.getDisplayName() + " • " + e.getKey(),
                                "Recess Separation (H11)",
                                "FAIL",
                                "<= " + maxH11 + " periods/week under H11",
                                e.getValue() + " periods/week",
                                String.format("Subject %s in %s has %d weekly periods, exceeding the maximum of %d possible when H11 requires repeated daily lectures to be split across recess (at most 2/recess day, 1/non-recess day). Enable recess on active days, reduce periods, or disable H11.",
                                        e.getKey(), sc.getDisplayName(), e.getValue(), maxH11)
                        ));
                    }
                    if (s7Hard && e.getValue() > maxS7) {
                        checks.add(new ValidationCheckResult(
                                "S7_Same_Subject_Adjacency_Capacity",
                                sc.getDisplayName() + " • " + e.getKey(),
                                "No Consecutive Same Subject (S7 Hard)",
                                "FAIL",
                                "<= " + maxS7 + " non-consecutive periods/week under S7 HARD",
                                e.getValue() + " periods/week",
                                String.format("Subject %s in %s has %d weekly periods, exceeding the maximum of %d non-consecutive slots available under S7 HARD mode.",
                                        e.getKey(), sc.getDisplayName(), e.getValue(), maxS7)
                        ));
                    }
                }
            }

            // H12 weekly capacity per regular theory subject (1-5/wk -> max 1/day, 6+/wk -> max 2/day)
            if (config.isHardConstraintEnabled("H12")) {
                int activeDayCount = 0;
                for (Day d : config.getDays()) {
                    if (config.getDailyPeriods(d) > 0) activeDayCount++;
                }
                Map<String, Integer> theoryTotals = new LinkedHashMap<>();
                for (TeachingAllocation a : cAllocs) {
                    if (a.getSubject() == null || !config.isRegularTheorySubject(a.getSubject())) continue;
                    String key = a.getSubject().getNormalizedName().toUpperCase().trim();
                    theoryTotals.merge(key, a.getPeriodCount(), Integer::sum);
                }
                for (Map.Entry<String, Integer> e : theoryTotals.entrySet()) {
                    int weeklyK = e.getValue();
                    int maxPerDay = (weeklyK <= 5) ? 1 : 2;
                    int maxWeekly = activeDayCount * maxPerDay;
                    if (weeklyK > maxWeekly) {
                        checks.add(new ValidationCheckResult(
                                "H12_Daily_Theory_Distribution_Capacity",
                                sc.getDisplayName() + " • " + e.getKey(),
                                "Daily Theory Distribution (H12)",
                                "FAIL",
                                "<= " + maxWeekly + " periods/week (max " + maxPerDay + "/day across " + activeDayCount + " days)",
                                weeklyK + " periods/week",
                                String.format("Theory subject %s in %s has %d weekly lectures, exceeding maximum %d allowed under H12 (max %d/day across %d active days).",
                                        e.getKey(), sc.getDisplayName(), weeklyK, maxWeekly, maxPerDay, activeDayCount)
                        ));
                    }
                }
            }
        }

        // 7. H13 Standard-Wide Synchronized Activities Feasibility
        if (config.isHardConstraintEnabled("H13")) {
            Map<String, Integer> facilityDemand = new LinkedHashMap<>();
            Map<String, Integer> instructorSyncLoad = new LinkedHashMap<>();
            for (SynchronizedActivity act : config.getActiveMandatoryActivities()) {
                List<SchoolClass> parts = act.resolveParticipatingClasses(recResult.classes());
                if (parts.isEmpty()) {
                    checks.add(new ValidationCheckResult(
                            "H13_Activity_No_Divisions",
                            act.getName() + " (Std " + act.getStandard() + ")",
                            "Synchronized Activity (H13)",
                            "FAIL",
                            ">= 1 participating division",
                            "0 divisions matched",
                            String.format("Mandatory synchronized activity '%s' for Standard %d matches no configured divisions.",
                                    act.getName(), act.getStandard())
                    ));
                    continue;
                }
                List<int[]> validStarts = act.getValidStartSlots(config);
                if (validStarts.size() < act.getWeeklyFrequency()) {
                    checks.add(new ValidationCheckResult(
                            "H13_Activity_Window_Capacity",
                            act.getName() + " (Std " + act.getStandard() + ")",
                            "Synchronized Activity (H13)",
                            "FAIL",
                            ">= " + act.getWeeklyFrequency() + " valid start slot(s)",
                            validStarts.size() + " valid start slot(s)",
                            String.format("Mandatory synchronized activity '%s' requires %d session(s)/week of %d period(s), but only %d valid start slot(s) exist without crossing recess or leaving eligible days/periods.",
                                    act.getName(), act.getWeeklyFrequency(), act.getSessionDurationPeriods(), validStarts.size())
                    ));
                }
                for (String tCode : act.getAllReferencedInstructorCodes(parts)) {
                    Teacher matched = recResult.teacherMap().get(tCode.toUpperCase());
                    if (matched == null) {
                        checks.add(new ValidationCheckResult(
                                "H13_Activity_Unknown_Instructor",
                                act.getName() + " • " + tCode,
                                "Synchronized Activity (H13)",
                                "FAIL",
                                "Registered faculty code",
                                tCode + " (not found)",
                                String.format("Synchronized activity '%s' requires instructor '%s', who is not defined in the faculty roster.",
                                        act.getName(), tCode)
                        ));
                    } else {
                        instructorSyncLoad.merge(matched.getCode(), act.getTotalPeriodsPerDivision(), Integer::sum);
                    }
                }
                String fac = act.getNormalizedFacility();
                if (fac != null) {
                    facilityDemand.merge(fac, act.getTotalPeriodsPerDivision(), Integer::sum);
                }
            }
            for (Map.Entry<String, Integer> e : facilityDemand.entrySet()) {
                if (e.getValue() > totalWeeklySlots) {
                    checks.add(new ValidationCheckResult(
                            "H13_Activity_Facility_Capacity",
                            e.getKey(),
                            "Shared Facility (H13)",
                            "FAIL",
                            "<= " + totalWeeklySlots + " slots/week",
                            e.getValue() + " slots required",
                            String.format("Facility '%s' is requested for %d synchronized activity periods/week, exceeding %d total available weekly slots.",
                                    e.getKey(), e.getValue(), totalWeeklySlots)
                    ));
                }
            }
            for (Map.Entry<String, Integer> e : instructorSyncLoad.entrySet()) {
                Teacher t = recResult.teacherMap().get(e.getKey());
                if (t == null) continue;
                int regLoad = recResult.allocations().stream()
                        .filter(a -> t.equals(a.getTeacher()))
                        .mapToInt(TeachingAllocation::getPeriodCount)
                        .sum();
                if (regLoad + e.getValue() > totalWeeklySlots) {
                    checks.add(new ValidationCheckResult(
                            "H13_Activity_Instructor_Capacity",
                            t.getFullName() + " (" + t.getCode() + ")",
                            "Activity Instructor (H13)",
                            "FAIL",
                            "<= " + totalWeeklySlots + " periods/week",
                            (regLoad + e.getValue()) + " (" + regLoad + " regular + " + e.getValue() + " sync)",
                            String.format("Instructor %s has %d regular + %d synchronized activity periods (%d total), exceeding %d weekly slots.",
                                    t.getCode(), regLoad, e.getValue(), regLoad + e.getValue(), totalWeeklySlots)
                    ));
                }
            }
        }

        if (h6Enabled || h7Enabled) {
            for (Map.Entry<Teacher, Integer> e : peLoadByTeacher.entrySet()) {
                if (e.getValue() > legalPESlotsPerWeek) {
                    Teacher peTeacher = e.getKey();
                    checks.add(new ValidationCheckResult(
                            "H6_H7_PE_Teacher_Capacity",
                            peTeacher.getFullName() + " (" + peTeacher.getCode() + ")",
                            "P.E. Faculty",
                            "FAIL",
                            "<= " + legalPESlotsPerWeek + " eligible P.E. slots/week",
                            e.getValue() + " P.E. periods",
                            String.format("P.E. teacher %s is assigned %d P.E. periods, exceeding the %d eligible time slots across the week under H6/H7.",
                                    peTeacher.getCode(), e.getValue(), legalPESlotsPerWeek)
                    ));
                }
            }
        }

        return checks;
    }

    public static int computeWeeklyMaxUnderH2(SchoolConfig config, int maxCont) {
        if (config == null || maxCont <= 0) return 0;
        int total = 0;
        for (Day d : config.getDays()) {
            int pDay = config.getDailyPeriods(d);
            boolean hasRecess = config.isRecessEnabled(d);
            int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
            if (hasRecess && recessP > 0 && recessP < pDay) {
                total += maxTeachableInSession(recessP, maxCont);
                total += maxTeachableInSession(pDay - recessP, maxCont);
            } else {
                total += maxTeachableInSession(pDay, maxCont);
            }
        }
        return total;
    }

    private static int maxTeachableInSession(int sessionLength, int maxCont) {
        if (sessionLength <= 0) return 0;
        if (maxCont >= sessionLength) return sessionLength;
        return sessionLength - (sessionLength / (maxCont + 1));
    }

    public static int computeLegalPESlotsInWeek(SchoolConfig config, int h6ProhibitedPeriod, boolean h7Enabled) {
        int total = 0;
        for (Day d : config.getDays()) {
            int pDay = config.getDailyPeriods(d);
            boolean hasRecess = config.isRecessEnabled(d);
            int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
            for (int p = 1; p <= pDay; p++) {
                if (h6ProhibitedPeriod > 0 && p == h6ProhibitedPeriod) continue;
                if (h7Enabled && hasRecess && recessP > 0 && p == recessP + 1) continue;
                total++;
            }
        }
        return total;
    }

    private static int computeMaxActivitySlotsInWeek(SchoolConfig config, int maxActPerDay) {
        int total = 0;
        for (Day d : config.getDays()) {
            total += Math.min(Math.max(0, maxActPerDay), config.getDailyPeriods(d));
        }
        return total;
    }

    public static int computeMaxRegularSubjectUnderH11(SchoolConfig config) {
        int total = 0;
        for (Day d : config.getDays()) {
            int pDay = config.getDailyPeriods(d);
            if (pDay <= 0) continue;
            boolean hasRecess = config.isRecessEnabled(d);
            int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
            if (hasRecess && recessP > 0 && recessP < pDay) {
                total += 2;
            } else {
                total += 1;
            }
        }
        return total;
    }

    public static int computeMaxRegularSubjectUnderS7Hard(SchoolConfig config) {
        int total = 0;
        for (Day d : config.getDays()) {
            int pDay = config.getDailyPeriods(d);
            if (pDay <= 0) continue;
            boolean hasRecess = config.isRecessEnabled(d);
            int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
            if (hasRecess && recessP > 0 && recessP < pDay) {
                total += (recessP + 1) / 2;
                total += ((pDay - recessP) + 1) / 2;
            } else {
                total += (pDay + 1) / 2;
            }
        }
        return total;
    }

    private static int computeMaxPePlusCompUnderH10(SchoolConfig config) {
        int total = 0;
        for (Day d : config.getDays()) {
            int pDay = config.getDailyPeriods(d);
            if (pDay <= 0) continue;
            boolean hasRecess = config.isRecessEnabled(d);
            int recessP = hasRecess ? config.getRecessAfterPeriod(d) : 0;
            if (hasRecess && recessP > 0 && recessP < pDay) {
                total += 2;
            } else {
                total += 1;
            }
        }
        return total;
    }

    public static void exportReport(List<ValidationCheckResult> results, String filePath) throws Exception {
        Files.createDirectories(Paths.get(filePath).getParent());
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(filePath))) {
            bw.write("Category,TargetEntity,Role,Status,Expected,Actual,IssueExplanation\n");
            for (ValidationCheckResult r : results) {
                bw.write(String.format("\"%s\",\"%s\",\"%s\",%s,\"%s\",\"%s\",\"%s\"\n",
                        escape(r.category()),
                        escape(r.targetEntity()),
                        escape(r.role()),
                        r.status(),
                        escape(r.expected()),
                        escape(r.actual()),
                        escape(r.issueExplanation())
                ));
            }
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\"", "\"\"");
    }
}
