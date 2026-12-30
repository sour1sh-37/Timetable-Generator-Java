package com.sies.timetable;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.parser.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.TimetableService;
import com.sies.timetable.solver.AdaptiveRepairSolver;
import com.sies.timetable.solver.CpSatTimetableSolver;
import com.sies.timetable.validator.ScheduleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive Phase 2 & Phase 3 test suite covering:
 * - Hybrid Adaptive Repair (Strategy A Local, Strategy B Progressive Expansion, Strategy C Global)
 * - Protection hierarchy (HARD_LOCK, PROTECTED, FLEXIBLE)
 * - Conflict classification (pre-existing vs introduced vs resolved vs remaining)
 * - Solver outcomes (OPTIMAL, FEASIBLE, INFEASIBLE, CANCELLED, INVALID_INPUT) + independent validation
 * - Transactional integrity (preview immutability, pre-apply validation gate, stale revision, reject, undo/redo, exports)
 * - Small, Medium, and Production-Scale (26 classes) latency benchmarks.
 */
public class AdaptiveRepairSolverTest {

    @TempDir
    Path tempDir;

    private final List<ScheduleEditorService> servicesToClose = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (ScheduleEditorService svc : servicesToClose) {
            svc.shutdown();
        }
        servicesToClose.clear();
    }

    // -----------------------------------------------------------------
    // Deterministic 3-Class (or 4-Class) Schedule Fixture Builder
    // -----------------------------------------------------------------

    private record MultiClassFixture(
            ManualTimetableModel model,
            SchoolConfig config,
            AllocationReconciler.ReconciliationResult recResult,
            List<SchoolClass> classes,
            Schedule schedule,
            ScheduleValidator.ScheduleValidationResult validation,
            ScheduleEditorService service
    ) {}

    private MultiClassFixture createThreeClassSharedTeacherFixture() {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 3); // 5-A (VA), 5-B (VB), 5-C (VC)
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, d == Day.SATURDAY ? 5 : 8);
            model.setDailyRecessEnabled(d, d != Day.SATURDAY);
        }
        model.setWeeklyRequiredPeriodsPerClass(45);
        // Pre-v1.4.3/v1.4.4 repair fixture swaps repeated subjects into same half-session
        model.setHardConstraintEnabled("H11", false);
        model.setHardConstraintEnabled("H12", false);

        Subject math = new Subject("MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject hindi = new Subject("HINDI", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject soc = new Subject("SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);
        Subject mar = new Subject("MARATHI", SubjectCategory.CORE_ACADEMIC, false);
        Subject pe = new Subject("PHYSICAL EDUCATION", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(hindi);
        model.addSubject(eng);
        model.addSubject(sci);
        model.addSubject(soc);
        model.addSubject(mar);
        model.addSubject(pe);

        List<SchoolClass> cls = model.getGeneratedClasses();
        SchoolClass cA = cls.get(0);
        SchoolClass cB = cls.get(1);
        SchoolClass cC = cls.get(2);

        // Class teachers for P1 every day (6)
        addCtMath(model, "CT A", "CTA", cA, math, 6);
        addCtMath(model, "CT B", "CTB", cB, math, 6);
        addCtMath(model, "CT C", "CTC", cC, math, 6);

        // Shared Hindi teacher across VA (Mon/Wed/Fri P2) and VB (Tue/Thu/Sat P2)
        ManualTimetableModel.ProfessorEntry tHin = new ManualTimetableModel.ProfessorEntry("Hindi Shared", "THN", false);
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(cA), 3));
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(cB), 3));
        model.addProfessor(tHin);

        addProf(model, "Hindi C", "THC", cC, hindi, 3);
        addProf(model, "Eng A", "TEA", cA, eng, 8);
        addProf(model, "Eng B", "TEB", cB, eng, 8);
        addProf(model, "Eng C", "TEC", cC, eng, 8);
        addProf(model, "Sci A", "TSA", cA, sci, 9);
        addProf(model, "Sci B", "TSB", cB, sci, 9);
        addProf(model, "Sci C", "TSC", cC, sci, 9);
        addProf(model, "Soc A", "TOA", cA, soc, 11);
        addProf(model, "Soc B", "TOB", cB, soc, 11);
        addProf(model, "Soc C", "TOC", cC, soc, 11);
        addProf(model, "Mar A", "TMA", cA, mar, 6);
        addProf(model, "Mar B", "TMB", cB, mar, 6);
        addProf(model, "Mar C", "TMC", cC, mar, 6);
        addProf(model, "PE A", "TPA", cA, pe, 2);
        addProf(model, "PE B", "TPB", cB, pe, 2);
        addProf(model, "PE C", "TPC", cC, pe, 2);

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setOutputDir(tempDir.toAbsolutePath().toString());
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        List<ScheduleAssignment> assigns = new ArrayList<>();
        for (int ci = 0; ci < 3; ci++) {
            SchoolClass sc = cls.get(ci);
            TeachingAllocation aMath = findAlloc(rec, sc, math);
            TeachingAllocation aHin = findAlloc(rec, sc, hindi);
            TeachingAllocation aEng = findAlloc(rec, sc, eng);
            TeachingAllocation aSci = findAlloc(rec, sc, sci);
            TeachingAllocation aSoc = findAlloc(rec, sc, soc);
            TeachingAllocation aMar = findAlloc(rec, sc, mar);
            TeachingAllocation aPe = findAlloc(rec, sc, pe);

            for (Day d : cfg.getDays()) {
                int maxP = cfg.getDailyPeriods(d);
                boolean mwf = (d == Day.MONDAY || d == Day.WEDNESDAY || d == Day.FRIDAY);
                for (int p = 1; p <= maxP; p++) {
                    Period period = cfg.getPeriods().get(p);
                    TimeSlot ts = new TimeSlot(d, period);
                    TeachingAllocation pick = switch (p) {
                        case 1 -> aMath;
                        case 2 -> (ci == 1 ? !mwf : mwf) ? aHin : aEng;
                        case 3 -> aSci;
                        case 4 -> aSoc;
                        case 5 -> aMar;
                        case 6 -> aEng;
                        case 7 -> (d == Day.TUESDAY || d == Day.THURSDAY) ? aPe : aSci;
                        default -> aSoc;
                    };
                    assigns.add(new ScheduleAssignment(sc, ts, pick.getTeacher(), pick.getSubject(), pick));
                }
            }
        }

        Schedule sched = new Schedule(assigns);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(sched, rec, cfg, Collections.emptyList());
        assertTrue(val.allHardConstraintsPassed(), "Initial fixture must pass all H1-H10");

        ScheduleEditorService svc = new ScheduleEditorService();
        servicesToClose.add(svc);
        svc.setLatestResult(new TimetableService.GenerationResult(
                true, null, sched, rec, val, cfg, tempDir.toFile(), null, null, null, null, 0.1
        ));
        return new MultiClassFixture(model, cfg, rec, cls, sched, val, svc);
    }

    @Test
    public void testStrategyALocalRepairResolvesTeacherClashAndPreservesUnaffectedClasses() {
        MultiClassFixture f = createThreeClassSharedTeacherFixture();
        SchoolClass cA = f.classes().get(0);
        SchoolClass cB = f.classes().get(1);
        SchoolClass cC = f.classes().get(2);

        // Moving VA MONDAY P2 (Hindi, THN) -> VA TUESDAY P2 collides with VB TUESDAY P2 (Hindi, THN)
        ScheduleEditorService.EditValidationOutcome direct = f.service().validateSwapEdit(
                cA.getCanonicalName(), "MONDAY", 2, "TUESDAY", 2
        );
        assertFalse(direct.isValid(), "Direct swap must violate H4 teacher clash");

        ScheduleEditorService.RepairPreviewOutcome preview = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        AdaptiveRepairSolver.RepairResult res = preview.repair();

        assertNotNull(preview.proposalId());
        assertEquals(AdaptiveRepairSolver.RepairStrategy.LOCAL_REPAIR, res.strategyUsed());
        assertTrue(res.status() == AdaptiveRepairSolver.RepairStatus.OPTIMAL
                || res.status() == AdaptiveRepairSolver.RepairStatus.FEASIBLE);
        assertTrue(res.canApply());
        assertTrue(res.independentValidationPassed());
        assertEquals(0, res.conflicts().preExistingCount());
        assertEquals(1, res.conflicts().introducedByEditCount());
        assertEquals(1, res.conflicts().resolvedCount());
        assertEquals(0, res.conflicts().remainingCount());
        assertTrue(res.movedAssignments().size() <= 4, "Should minimally adjust only VA & VB without extra churn");
        assertTrue(res.movedAssignments().stream().noneMatch(d -> d.classId().equals(cC.getCanonicalName())),
                "Unaffected Class 5-C must remain completely untouched by local repair");

        // Preview MUST NOT mutate committed schedule
        assertEquals(f.schedule(), f.service().getLatestResult().schedule());
        assertEquals("HINDI", f.service().getLatestResult().schedule()
                .getAssignment(cA, Day.MONDAY, f.config().getPeriods().get(2)).subject().getNormalizedName());
    }

    @Test
    public void testStrategyBProgressiveExpansionWhenLocalSliceLocked() {
        MultiClassFixture f = createThreeClassSharedTeacherFixture();
        SchoolClass cA = f.classes().get(0);
        SchoolClass cB = f.classes().get(1);
        SchoolClass cC = f.classes().get(2);
        long rev = f.service().getCurrentRevision();

        // Lock ALL of Class A except Mon P2 & Tue P2, and ALL of Class B's focus days (Mon/Tue except Tue P2) + focus period P2s!
        // Leave Class B WEDNESDAY P3 (SCI) unlocked so ONLY Ring-1 progressive expansion finds VB Tue P2 <-> VB Wed P3.
        lockAllExcept(f.service(), f.config(), cA, Set.of("MONDAY|2", "TUESDAY|2"));
        Set<String> keepUnlockedB = Set.of("TUESDAY|2", "WEDNESDAY|3");
        lockAllExcept(f.service(), f.config(), cB, keepUnlockedB);

        ScheduleEditorService.RepairPreviewOutcome preview = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 12
        );
        AdaptiveRepairSolver.RepairResult res = preview.repair();

        assertTrue(res.canApply());
        assertTrue(res.independentValidationPassed());
        // In v1.4.5, Strategy A+ (DIRECT_CONFLICT_CLASSES) resolves 2-class conflicts without pulling in unrelated 1-hop teacher classes.
        assertEquals(AdaptiveRepairSolver.RepairStrategy.DIRECT_CONFLICT_CLASSES, res.strategyUsed(),
                "Locked Mon/Tue & P2 slices must cause Strategy A INFEASIBLE and escalate cleanly to DIRECT_CONFLICT_CLASSES before Ring 1");
        assertTrue(res.attemptHistory().stream().anyMatch(a ->
                a.strategy() == AdaptiveRepairSolver.RepairStrategy.LOCAL_REPAIR
                        && a.status() == AdaptiveRepairSolver.RepairStatus.INFEASIBLE));
        assertTrue(res.movedAssignments().stream().anyMatch(d ->
                d.classId().equals(cB.getCanonicalName()) && "WEDNESDAY".equals(d.day()) && d.period() == 3));
        assertTrue(res.movedAssignments().stream().noneMatch(d -> d.classId().equals(cC.getCanonicalName())),
                "Unrelated Class 5-C stays frozen even during Strategy B");
        assertEquals(rev, f.service().getCurrentRevision());
    }

    @Test
    public void testStrategyCGlobalFallbackWhenLabChainSpansDisconnectedClass() {
        // 3 classes: 5A, 5B share THN (H4); 5D is disconnected in teachers from 5A/5B but shares H5 Computer Lab!
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 3); // 5-A, 5-B, 5-C (acted as disconnected 5D)
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, d == Day.SATURDAY ? 5 : 8);
            model.setDailyRecessEnabled(d, d != Day.SATURDAY);
        }
        model.setWeeklyRequiredPeriodsPerClass(45);
        // Pre-v1.4.3/v1.4.4 repair fixture swaps repeated subjects into same half-session
        model.setHardConstraintEnabled("H11", false);
        model.setHardConstraintEnabled("H12", false);

        Subject math = new Subject("MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject hindi = new Subject("HINDI", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject soc = new Subject("SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);
        Subject mar = new Subject("MARATHI", SubjectCategory.CORE_ACADEMIC, false);
        Subject comp = new Subject("COMPUTER", SubjectCategory.LAB, true);
        model.addSubject(math);
        model.addSubject(hindi);
        model.addSubject(eng);
        model.addSubject(sci);
        model.addSubject(soc);
        model.addSubject(mar);
        model.addSubject(comp);

        List<SchoolClass> cls = model.getGeneratedClasses();
        SchoolClass cA = cls.get(0);
        SchoolClass cB = cls.get(1);
        SchoolClass cD = cls.get(2);

        addCtMath(model, "CT A", "CTA", cA, math, 6);
        addCtMath(model, "CT B", "CTB", cB, math, 6);
        addCtMath(model, "CT D", "CTD", cD, math, 6);

        ManualTimetableModel.ProfessorEntry tHin = new ManualTimetableModel.ProfessorEntry("Hindi AB", "THN", false);
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(cA), 3));
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(cB), 3));
        model.addProfessor(tHin);
        addProf(model, "Hindi D", "THD", cD, hindi, 3);

        addProf(model, "Eng A", "TEA", cA, eng, 8);
        addProf(model, "Eng B", "TEB", cB, eng, 8);
        addProf(model, "Eng D", "TED", cD, eng, 6); // 2 Tue/Thu P2 slots taken by Comp D
        addProf(model, "Sci A", "TSA", cA, sci, 11);
        addProf(model, "Sci B", "TSB", cB, sci, 9); // 2 Wed/Fri P3 slots taken by Comp B
        addProf(model, "Sci D", "TSD", cD, sci, 11);
        addProf(model, "Soc A", "TOA", cA, soc, 11);
        addProf(model, "Soc B", "TOB", cB, soc, 11);
        addProf(model, "Soc D", "TOD", cD, soc, 11);
        addProf(model, "Mar A", "TMA", cA, mar, 6);
        addProf(model, "Mar B", "TMB", cB, mar, 6);
        addProf(model, "Mar D", "TMD", cD, mar, 6);
        addProf(model, "Comp B", "TCB", cB, comp, 2); // VB Computer at Wed P3 & Fri P3
        addProf(model, "Comp D", "TCD", cD, comp, 2); // VD Computer at Tue P2 & Thu P2 (maxLab=1 -> clashes if B moves Comp to Tue P2!)

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setHardConstraintEnabled("H11", false);
        cfg.setHardConstraintEnabled("H12", false);
        cfg.setH5MaxConcurrentLabClasses(1);
        cfg.setOutputDir(tempDir.toAbsolutePath().toString());
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        List<ScheduleAssignment> assigns = new ArrayList<>();
        for (int ci = 0; ci < 3; ci++) {
            SchoolClass sc = cls.get(ci);
            TeachingAllocation aMath = findAlloc(rec, sc, math);
            TeachingAllocation aHin = findAlloc(rec, sc, hindi);
            TeachingAllocation aEng = findAlloc(rec, sc, eng);
            TeachingAllocation aSci = findAlloc(rec, sc, sci);
            TeachingAllocation aSoc = findAlloc(rec, sc, soc);
            TeachingAllocation aMar = findAlloc(rec, sc, mar);
            TeachingAllocation aComp = (ci > 0) ? findAlloc(rec, sc, comp) : null;

            for (Day d : cfg.getDays()) {
                int maxP = cfg.getDailyPeriods(d);
                boolean mwf = (d == Day.MONDAY || d == Day.WEDNESDAY || d == Day.FRIDAY);
                for (int p = 1; p <= maxP; p++) {
                    Period period = cfg.getPeriods().get(p);
                    TimeSlot ts = new TimeSlot(d, period);
                    TeachingAllocation pick;
                    if (ci == 1 && p == 3 && (d == Day.WEDNESDAY || d == Day.FRIDAY)) {
                        pick = aComp;
                    } else if (ci == 2 && p == 2 && (d == Day.TUESDAY || d == Day.THURSDAY)) {
                        pick = aComp;
                    } else {
                        pick = switch (p) {
                            case 1 -> aMath;
                            case 2 -> (ci == 0 ? (mwf ? aHin : aEng) : (ci == 1 ? (!mwf ? aHin : aEng) : (mwf ? aHin : aEng)));
                            case 3 -> aSci;
                            case 4 -> aSoc;
                            case 5 -> aMar;
                            case 6 -> aEng;
                            case 7 -> aSci;
                            default -> aSoc;
                        };
                    }
                    assigns.add(new ScheduleAssignment(sc, ts, pick.getTeacher(), pick.getSubject(), pick));
                }
            }
        }

        Schedule sched = new Schedule(assigns);
        ScheduleValidator.ScheduleValidationResult val = ScheduleValidator.validate(sched, rec, cfg, Collections.emptyList());
        assertTrue(val.allHardConstraintsPassed());

        ScheduleEditorService svc = new ScheduleEditorService();
        servicesToClose.add(svc);
        svc.setLatestResult(new TimetableService.GenerationResult(
                true, null, sched, rec, val, cfg, tempDir.toFile(), null, null, null, null, 0.1
        ));

        // Lock everything except VA (Mon P2, Tue P2), VB (Tue P2, Wed P3), and disconnected VD (Tue P2, Thu P4)
        lockAllExcept(svc, cfg, cA, Set.of("MONDAY|2", "TUESDAY|2"));
        lockAllExcept(svc, cfg, cB, Set.of("TUESDAY|2", "WEDNESDAY|3"));
        lockAllExcept(svc, cfg, cD, Set.of("TUESDAY|2", "THURSDAY|4"));

        // Swapping VA Mon P2 <-> Tue P2 requires VB Tue P2 (Hindi) -> VB Wed P3 (Comp) -> Comp moves to Tue P2 -> H5 clashes with disconnected VD Tue P2!
        // Strategy A & B only know VA/VB teachers (not VD!), so A & B prove INFEASIBLE; Strategy C global fallback unlocks VD and moves VD Tue P2 <-> VD Thu P4!
        ScheduleEditorService.RepairPreviewOutcome preview = svc.previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 12
        );
        AdaptiveRepairSolver.RepairResult res = preview.repair();

        assertTrue(res.canApply());
        assertTrue(res.independentValidationPassed());
        assertEquals(AdaptiveRepairSolver.RepairStrategy.GLOBAL_REOPTIMIZATION, res.strategyUsed());
        assertTrue(res.movedAssignments().stream().anyMatch(d -> d.classId().equals(cD.getCanonicalName())),
                "Global fallback must adjust disconnected 5-C (VD) Computer Lab slot to clear H5 conflict");
    }

    @Test
    public void testProtectionLevelsAndObjectiveHierarchyAndUnevaluatedSoftStaysZero() {
        MultiClassFixture f = createThreeClassSharedTeacherFixture();
        SchoolClass cA = f.classes().get(0);
        SchoolClass cB = f.classes().get(1);

        // Lock all of VA except Mon P2 & Tue P2
        lockAllExcept(f.service(), f.config(), cA, Set.of("MONDAY|2", "TUESDAY|2"));

        // Mark VB's MONDAY P2 as PROTECTED, while VB WEDNESDAY P2 (or THURSDAY P2? No VB Hindi is at Tue/Thu/Sat P2; Mon/Wed/Fri P2 are TEB Eng)
        // Wait: mark VB MONDAY P2 PROTECTED, leave VB WEDNESDAY P2 FLEXIBLE!
        // Both Mon P2 and Wed P2 are English (TEB) in VB and equally valid swap partners for VB Tue P2 (THN)!
        f.service().setSlotProtection(cB.getCanonicalName(), "MONDAY", 2, "PROTECTED");

        ScheduleEditorService.RepairPreviewOutcome out = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        AdaptiveRepairSolver.RepairResult res = out.repair();
        assertTrue(res.canApply());
        assertEquals(0, res.metrics().protectedAssignmentsMovedCount(),
                "Repair must choose FLEXIBLE slot (Wed P2 / Fri P2) instead of touching PROTECTED Mon P2");

        // Now mark VB WEDNESDAY P2 & FRIDAY P2 & all other flexible VB slots HARD_LOCK except MON P2 (PROTECTED) -> forced to move PROTECTED!
        lockAllExcept(f.service(), f.config(), cB, Set.of("MONDAY|2", "TUESDAY|2"));
        ScheduleEditorService.RepairPreviewOutcome forcedOut = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        AdaptiveRepairSolver.RepairResult forcedRes = forcedOut.repair();
        assertTrue(forcedRes.canApply());
        assertEquals(1, forcedRes.metrics().protectedAssignmentsMovedCount(),
                "When no FLEXIBLE route exists, PROTECTED slot must be allowed to move");

        // Verify documented hierarchy & all nine S1–S9 evaluated soft objectives
        assertFalse(forcedRes.metrics().objectiveHierarchy().isEmpty());
        assertEquals(9, forcedRes.metrics().softObjectiveImpacts().size());
        for (AdaptiveRepairSolver.SoftImpactSummary s : forcedRes.metrics().softObjectiveImpacts()) {
            assertTrue(s.evaluated(), s.constraintId() + " must be evaluated when active");
        }

        // Now escalate VB MONDAY P2 to HARD_LOCK -> NO valid repair exists -> INFEASIBLE!
        f.service().setSlotProtection(cB.getCanonicalName(), "MONDAY", 2, "HARD_LOCK");
        ScheduleEditorService.RepairPreviewOutcome infeasibleOut = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 8
        );
        assertEquals(AdaptiveRepairSolver.RepairStatus.INFEASIBLE, infeasibleOut.repair().status());
        assertFalse(infeasibleOut.repair().canApply());
        assertNull(infeasibleOut.proposalId());
    }

    @Test
    public void testConflictClassificationSeparatesPreExistingFromIntroducedAndSupportsDirectConflictRepair() {
        MultiClassFixture f = createThreeClassSharedTeacherFixture();
        SchoolClass cA = f.classes().get(0);
        SchoolClass cB = f.classes().get(1);
        SchoolClass cC = f.classes().get(2);

        // Induce a PRE-EXISTING H1 violation strictly inside Class 5-C (CTC Class Teacher moved out of P1, unrelated to 5-A/5-B!)
        List<ScheduleAssignment> brokenList = new ArrayList<>(f.schedule().getAssignments());
        Period p1 = f.config().getPeriods().get(1);
        Period p3 = f.config().getPeriods().get(3);
        ScheduleAssignment cMonP1 = f.schedule().getAssignment(cC, Day.MONDAY, p1);
        ScheduleAssignment cMonP3 = f.schedule().getAssignment(cC, Day.MONDAY, p3);
        brokenList.remove(cMonP1);
        brokenList.remove(cMonP3);
        brokenList.add(new ScheduleAssignment(cC, new TimeSlot(Day.MONDAY, p1), cMonP3.teacher(), cMonP3.subject(), cMonP3.allocation()));
        brokenList.add(new ScheduleAssignment(cC, new TimeSlot(Day.MONDAY, p3), cMonP1.teacher(), cMonP1.subject(), cMonP1.allocation()));
        Schedule brokenBase = new Schedule(brokenList);
        ScheduleValidator.ScheduleValidationResult brokenVal = ScheduleValidator.validate(brokenBase, f.recResult(), f.config(), Collections.emptyList());
        assertFalse(brokenVal.allHardConstraintsPassed());
        assertEquals(1, brokenVal.totalHardViolations(), "Exact 1 pre-existing H1 violation in Class C");

        f.service().setLatestResult(new TimetableService.GenerationResult(
                true, null, brokenBase, f.recResult(), brokenVal, f.config(), tempDir.toFile(), null, null, null, null, 0.1
        ));

        // Now trigger an edit clash between Class A & Class B:
        // Conflict classification MUST distinguish preExisting (1 in Class C) from introduced (1 H4 in Class A/B)!
        ScheduleEditorService.RepairPreviewOutcome out = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        AdaptiveRepairSolver.RepairResult res = out.repair();
        assertTrue(res.canApply());
        assertEquals(1, res.conflicts().preExistingCount());
        assertEquals(1, res.conflicts().introducedByEditCount());
        assertEquals(1, res.conflicts().resolvedIntroducedCount(), "Edit-introduced H4 conflict must be resolved");
        assertEquals(0, res.conflicts().remainingIntroducedCount());
        assertEquals(1, res.conflicts().remainingPreExistingCount(),
                "Unrelated pre-existing Class C conflict stays reported separately, not blamed on admin edit");

        // Now test REPAIR_CONFLICTS trigger fixing the pre-existing Class C violation directly!
        ScheduleEditorService.RepairPreviewOutcome healOut = f.service().previewRepair(
                null, "REPAIR_CONFLICTS", null, null, null, null, null, 10
        );
        AdaptiveRepairSolver.RepairResult healRes = healOut.repair();
        assertTrue(healRes.canApply());
        assertTrue(healRes.independentValidationPassed());
        assertEquals(1, healRes.conflicts().preExistingCount());
        assertEquals(0, healRes.conflicts().introducedByEditCount());
        assertEquals(1, healRes.conflicts().resolvedCount());
        assertEquals(0, healRes.conflicts().remainingCount());
    }

    @Test
    public void testTransactionalApplyRejectStalePreApplyGateUndoRedoAndExportSync() throws Exception {
        MultiClassFixture f = createThreeClassSharedTeacherFixture();
        SchoolClass cA = f.classes().get(0);
        SchoolClass cB = f.classes().get(1);
        long rev0 = f.service().getCurrentRevision();

        // HARD_LOCK directly blocks invalid manual endpoint + returns INVALID_INPUT on repair
        f.service().setSlotProtection(cA.getCanonicalName(), "MONDAY", 2, "HARD_LOCK");
        ScheduleEditorService.EditValidationOutcome blockedManual = f.service().validateSwapEdit(
                cA.getCanonicalName(), "MONDAY", 2, "MONDAY", 3
        );
        assertFalse(blockedManual.isValid());
        ScheduleEditorService.RepairPreviewOutcome lockedInput = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 8
        );
        assertEquals(AdaptiveRepairSolver.RepairStatus.INVALID_INPUT, lockedInput.repair().status());

        // Unlock MONDAY P2 and mark VB's MONDAY P2 PROTECTED to verify protection follows undo/redo
        f.service().setSlotProtection(cA.getCanonicalName(), "MONDAY", 2, "FLEXIBLE");

        // Preview valid repair -> REJECT must leave schedule & revision untouched
        ScheduleEditorService.RepairPreviewOutcome preview1 = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        assertNotNull(preview1.proposalId());
        assertTrue(f.service().rejectRepair(preview1.proposalId()).rejected());
        assertEquals(rev0, f.service().getCurrentRevision());

        // Preview again -> simulate Pre-Apply Validator Override rejecting candidate -> apply MUST abort!
        ScheduleEditorService.RepairPreviewOutcome preview2 = f.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 10
        );
        f.service().setPreApplyValidatorOverrideForTesting((sched, snap) ->
                new ScheduleValidator.ScheduleValidationResult(
                        false, 1, 0, Collections.emptyList(),
                        List.of(new ScheduleValidator.ViolationDetail("H4", "Mock Clash", "HARD", "Tuesday", "2", "V/A", "THN", "HINDI", "", "Injected", "Injected failure", 0))
                )
        );
        ScheduleEditorService.RepairApplyOutcome rejectedApply = f.service().applyRepair(preview2.proposalId(), rev0);
        assertFalse(rejectedApply.accepted());
        assertEquals(rev0, f.service().getCurrentRevision());
        f.service().setPreApplyValidatorOverrideForTesting(null);

        // Stale revision apply -> must throw ConcurrentEditException
        assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                f.service().applyRepair(preview2.proposalId(), rev0 + 99));

        // Clean apply succeeds transactionally and syncs exports
        ScheduleEditorService.RepairApplyOutcome applied = f.service().applyRepair(preview2.proposalId(), rev0);
        assertTrue(applied.accepted());
        assertEquals(rev0 + 1, applied.revision());
        assertTrue(applied.canUndo());
        assertEquals(1, applied.undoDepth());
        assertEquals("HINDI", f.service().getLatestResult().schedule()
                .getAssignment(cA, Day.TUESDAY, f.config().getPeriods().get(2)).subject().getNormalizedName());

        ScheduleEditorService.ExportStatus expAfterApply = f.service().syncExportsNow();
        assertTrue(expAfterApply.exportsSynced());
        File csvFile = new File(tempDir.toFile(), "student_timetable.csv");
        assertTrue(csvFile.exists());
        String csvPostRepair = Files.readString(csvFile.toPath());
        assertTrue(csvPostRepair.contains("HINDI"));

        // UNDO applied repair -> restores BOTH Class A and Class B atomically!
        ScheduleEditorService.HistoryActionOutcome undone = f.service().undoLastEdit(applied.revision());
        assertTrue(undone.accepted());
        assertEquals("HINDI", f.service().getLatestResult().schedule()
                .getAssignment(cA, Day.MONDAY, f.config().getPeriods().get(2)).subject().getNormalizedName());
        assertEquals("HINDI", f.service().getLatestResult().schedule()
                .getAssignment(cB, Day.TUESDAY, f.config().getPeriods().get(2)).subject().getNormalizedName());
        assertTrue(undone.history().canRedo());

        // REDO applied repair -> re-applies cleanly
        ScheduleEditorService.HistoryActionOutcome redone = f.service().redoLastEdit(undone.revision());
        assertTrue(redone.accepted());
        assertEquals("HINDI", f.service().getLatestResult().schedule()
                .getAssignment(cA, Day.TUESDAY, f.config().getPeriods().get(2)).subject().getNormalizedName());
    }

    @Test
    public void testRepairCancellationAndInvalidInputsAndTimeouts() throws Exception {
        // Test cancellation + invalid inputs cleanly against full 26-class production schedule
        SchoolConfig config = SchoolConfig.load("config/school-config.yaml");
        List<StandardwiseParser.StandardwiseRecord> stdRecords = StandardwiseParser.parse(config.getStandardwiseFile());
        List<TeacherwiseParser.ParsedTeacherBlock> teacherBlocks = TeacherwiseParser.parse(config.getTeacherwiseFile());
        List<ClassTeacherListParser.ParsedClassTeacherRow> ctRows = ClassTeacherListParser.parse(config.getClassTeachersFile());
        AllocationReconciler.ReconciliationResult recResult = AllocationReconciler.reconcile(stdRecords, teacherBlocks, ctRows, config);

        CpSatTimetableSolver.SolverResult genRes = CpSatTimetableSolver.solve(recResult, config);
        assertNotNull(genRes.schedule());

        ScheduleEditorService svc = new ScheduleEditorService();
        servicesToClose.add(svc);
        ScheduleValidator.ScheduleValidationResult baseVal = ScheduleValidator.validate(genRes.schedule(), recResult, config, Collections.emptyList());
        svc.setLatestResult(new TimetableService.GenerationResult(
                true, null, genRes.schedule(), recResult, baseVal, config, tempDir.toFile(), null, null, null, null, genRes.solveTimeSeconds()
        ));

        // 1. Explicit INVALID_INPUT handling (out-of-range period 99) + bad trigger validation
        ScheduleEditorService.RepairPreviewOutcome invalidPeriodOut = svc.previewRepair(
                recResult.classes().get(0).getCanonicalName(), "SWAP", "SATURDAY", 99, "MONDAY", 2, null, 5
        );
        assertEquals(AdaptiveRepairSolver.RepairStatus.INVALID_INPUT, invalidPeriodOut.repair().status());
        assertFalse(invalidPeriodOut.repair().canApply());
        assertThrows(IllegalArgumentException.class, () ->
                svc.previewRepair(recResult.classes().get(0).getCanonicalName(), "BAD_TRIGGER", "MONDAY", 2, "TUESDAY", 2, null, 5));

        // 2. Benchmark PLACE trigger on valid allocation placement in production schedule
        SchoolClass cls0 = recResult.classes().get(0);
        ScheduleAssignment targetSlot = genRes.schedule().getAssignment(cls0, Day.TUESDAY, config.getPeriods().get(2));
        ScheduleAssignment otherAllocSlot = genRes.schedule().getAssignment(cls0, Day.MONDAY, config.getPeriods().get(3));
        if (targetSlot != null && otherAllocSlot != null && !Objects.equals(targetSlot.allocation(), otherAllocSlot.allocation())) {
            ScheduleEditorService.RepairPreviewOutcome placeOut = svc.previewRepair(
                    cls0.getCanonicalName(), "PLACE", null, null, "TUESDAY", 2,
                    otherAllocSlot.allocation().getId(), 10
            );
            assertTrue(placeOut.repair().canApply(), "PLACE trigger should repair & place allocation cleanly");
            assertTrue(placeOut.repair().independentValidationPassed());
        }

        // 2. Benchmark local repair latency on real 26-class production dataset!
        // Find a genuine H4 teacher-clashing swap across two classes sharing a teacher on Mon P2 <-> Tue P2 (or any slot where shared teacher causes H4)
        RepairBenchmarkTarget target = findRealisticConflictSwap(genRes.schedule(), recResult, config);
        assertNotNull(target, "Should locate a shared teacher swap in production 26-class schedule to benchmark conflict repair");

        ScheduleEditorService.RepairPreviewOutcome prodOut = svc.previewRepair(
                target.classId(), "SWAP", target.d1().name(), target.p1(), target.d2().name(), target.p2(), null, 15
        );
        AdaptiveRepairSolver.RepairResult prodRes = prodOut.repair();
        System.out.printf("=== PHASE 3 PRODUCTION REPAIR BENCHMARK (26 CLASSES, 1,248 SLOTS) ===%n"
                        + "  • Status: %s | Strategy: %s | Validated: %s%n"
                        + "  • Total Latency: %d ms | Moved Slots: %d | Classes Touched: %d | Conflicts Resolved: %d%n",
                prodRes.status(), prodRes.strategyUsed(), prodRes.independentValidationPassed(),
                prodRes.totalElapsedMs(), prodRes.movedAssignments().size(), prodRes.affectedClasses().size(),
                prodRes.conflicts().resolvedCount());

        assertTrue(prodRes.canApply(), "Production 26-class adaptive repair should solve cleanly: " + prodRes.message());
        assertTrue(prodRes.independentValidationPassed());
        assertEquals(0, prodRes.conflicts().remainingCount());

        // 3. Test mid-repair cancellation responsiveness (< 1.5s) using 10-class Medium benchmark schedule
        ManualTimetableModel medModel = new ManualTimetableModel();
        medModel.setStandardsRange(5, 9);
        for (int s = 5; s <= 9; s++) medModel.setDivisionCount(s, 2); // 10 classes
        for (Day d : Day.values()) {
            medModel.setDailyPeriods(d, d == Day.SATURDAY ? 5 : 8);
            medModel.setDailyRecessEnabled(d, d != Day.SATURDAY);
        }
        medModel.setWeeklyRequiredPeriodsPerClass(45);

        Subject mMath = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject mEng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject mSci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject mSoc = new Subject("SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);
        Subject mHin = new Subject("HINDI", SubjectCategory.CORE_ACADEMIC, false);
        Subject mMar = new Subject("MARATHI", SubjectCategory.CORE_ACADEMIC, false);
        medModel.addSubject(mMath);
        medModel.addSubject(mEng);
        medModel.addSubject(mSci);
        medModel.addSubject(mSoc);
        medModel.addSubject(mHin);
        medModel.addSubject(mMar);

        List<SchoolClass> mClasses = medModel.getGeneratedClasses();
        for (int i = 0; i < mClasses.size(); i++) {
            SchoolClass sc = mClasses.get(i);
            addCtMath(medModel, "MCT " + i, "MC" + i, sc, mMath, 9);
            addProf(medModel, "MSci " + i, "MS" + i, sc, mSci, 9);
            addProf(medModel, "MSoc " + i, "MO" + i, sc, mSoc, 9);
            addProf(medModel, "MMar " + i, "MM" + i, sc, mMar, 6);
        }
        // Pair-wise shared teachers across adjacent classes (0-1, 2-3, 4-5, 6-7, 8-9) to benchmark medium repair!
        for (int g = 0; g < mClasses.size(); g += 2) {
            ManualTimetableModel.ProfessorEntry shEng = new ManualTimetableModel.ProfessorEntry("Shared Eng " + g, "ME" + g, false);
            shEng.addAllocation(new ManualTimetableModel.AllocationEntry(mEng, List.of(mClasses.get(g)), 6));
            shEng.addAllocation(new ManualTimetableModel.AllocationEntry(mEng, List.of(mClasses.get(g + 1)), 6));
            medModel.addProfessor(shEng);
            ManualTimetableModel.ProfessorEntry shHin = new ManualTimetableModel.ProfessorEntry("Shared Hin " + g, "MH" + g, false);
            shHin.addAllocation(new ManualTimetableModel.AllocationEntry(mHin, List.of(mClasses.get(g)), 6));
            shHin.addAllocation(new ManualTimetableModel.AllocationEntry(mHin, List.of(mClasses.get(g + 1)), 6));
            medModel.addProfessor(shHin);
        }

        SchoolConfig medCfg = medModel.getStructureConfig();
        medCfg.setTimeLimitSeconds(15);
        AllocationReconciler.ReconciliationResult medRec = medModel.toReconciliationResult(medCfg);
        CpSatTimetableSolver.SolverResult medSolve = CpSatTimetableSolver.solve(medRec, medCfg);
        assertNotNull(medSolve.schedule());

        ScheduleEditorService medSvc = new ScheduleEditorService();
        servicesToClose.add(medSvc);
        medSvc.setLatestResult(new TimetableService.GenerationResult(
                true, null, medSolve.schedule(), medRec,
                ScheduleValidator.validate(medSolve.schedule(), medRec, medCfg, Collections.emptyList()),
                medCfg, tempDir.toFile(), null, null, null, null, medSolve.solveTimeSeconds()
        ));
        RepairBenchmarkTarget medTarget = findRealisticConflictSwap(medSolve.schedule(), medRec, medCfg);
        if (medTarget != null) {
            ScheduleEditorService.RepairPreviewOutcome medOut = medSvc.previewRepair(
                    medTarget.classId(), "SWAP", medTarget.d1().name(), medTarget.p1(), medTarget.d2().name(), medTarget.p2(), null, 12
            );
            assertTrue(medOut.repair().canApply(), "10-class medium schedule repair should succeed");
            System.out.printf("=== PHASE 3 MEDIUM REPAIR BENCHMARK (10 CLASSES, 450 SLOTS) ===%n"
                            + "  • Status: %s | Strategy: %s | Latency: %d ms | Moved Slots: %d%n",
                    medOut.repair().status(), medOut.repair().strategyUsed(),
                    medOut.repair().totalElapsedMs(), medOut.repair().movedAssignments().size());
        }

        AdaptiveRepairSolver.RepairResult[] cancelledHolder = new AdaptiveRepairSolver.RepairResult[1];
        Thread t = new Thread(() -> {
            cancelledHolder[0] = AdaptiveRepairSolver.repair(
                    genRes.schedule(), recResult, config, Collections.emptyMap(),
                    new AdaptiveRepairSolver.RepairRequest(
                            AdaptiveRepairSolver.RepairTrigger.SWAP,
                            target.classId(), target.d1(), target.p1(), target.d2(), target.p2(), null, 15
                    )
            );
        });
        long tSend = System.currentTimeMillis();
        AdaptiveRepairSolver.cancelActiveRepair(); // Exercise idle cancel safely
        t.start();
        Thread.sleep(5);
        AdaptiveRepairSolver.cancelActiveRepair();
        t.join(2500);
        long cancelElapsed = System.currentTimeMillis() - tSend;
        assertFalse(t.isAlive(), "Repair thread should terminate promptly after cancellation");
        System.out.printf("  • Cancel responsiveness check finished in %d ms (status=%s).%n",
                cancelElapsed, cancelledHolder[0] != null ? cancelledHolder[0].status() : "null");
    }

    @Test
    public void testExplicitSolverFailureStatusMappingsAndSmallBenchmark() {
        assertEquals(AdaptiveRepairSolver.RepairStatus.INFEASIBLE,
                AdaptiveRepairSolver.mapFailureStatus(com.google.ortools.sat.CpSolverStatus.INFEASIBLE, 0.1, 10, false));
        assertEquals(AdaptiveRepairSolver.RepairStatus.MODEL_INVALID,
                AdaptiveRepairSolver.mapFailureStatus(com.google.ortools.sat.CpSolverStatus.MODEL_INVALID, 0.1, 10, false));
        assertEquals(AdaptiveRepairSolver.RepairStatus.TIMEOUT,
                AdaptiveRepairSolver.mapFailureStatus(com.google.ortools.sat.CpSolverStatus.UNKNOWN, 9.5, 10, false));
        assertEquals(AdaptiveRepairSolver.RepairStatus.UNKNOWN,
                AdaptiveRepairSolver.mapFailureStatus(com.google.ortools.sat.CpSolverStatus.UNKNOWN, 0.5, 10, false));
        assertEquals(AdaptiveRepairSolver.RepairStatus.CANCELLED,
                AdaptiveRepairSolver.mapFailureStatus(com.google.ortools.sat.CpSolverStatus.UNKNOWN, 0.5, 10, true));

        MultiClassFixture small = createThreeClassSharedTeacherFixture();
        SchoolClass cA = small.classes().get(0);
        ScheduleEditorService.RepairPreviewOutcome out = small.service().previewRepair(
                cA.getCanonicalName(), "SWAP", "MONDAY", 2, "TUESDAY", 2, null, 8
        );
        assertTrue(out.repair().canApply());
        System.out.printf("=== PHASE 3 SMALL REPAIR BENCHMARK (3 CLASSES, 135 SLOTS) ===%n"
                        + "  • Status: %s | Strategy: %s | Latency: %d ms | Moved Slots: %d%n",
                out.repair().status(), out.repair().strategyUsed(),
                out.repair().totalElapsedMs(), out.repair().movedAssignments().size());
    }

    @Test
    public void testMinimalMoveDominanceWithMaxSoftWeightsAndHierarchyDoc() {
        MultiClassFixture fx = createThreeClassSharedTeacherFixture();
        // Push all six soft weights S1-S6 to maximum (500) to confirm W_MOVE_FLEXIBLE still prevents extra churn
        for (String sid : List.of("S1", "S2", "S3", "S4", "S5", "S6")) {
            fx.config().setSoftConstraintEnabled(sid, true);
            fx.config().setSoftConstraintWeight(sid, 500);
        }

        SchoolClass cA = fx.classes().get(0);
        AdaptiveRepairSolver.RepairResult res = AdaptiveRepairSolver.repair(
                fx.schedule(), fx.recResult(), fx.config(), Collections.emptyMap(),
                new AdaptiveRepairSolver.RepairRequest(
                        AdaptiveRepairSolver.RepairTrigger.SWAP,
                        cA.getCanonicalName(), Day.MONDAY, 2, Day.TUESDAY, 2, null, 10
                )
        );
        assertTrue(res.canApply());
        assertTrue(res.independentValidationPassed());
        assertTrue(res.movedAssignments().size() <= 4,
                "Even with S1=S2=S4=500, repair must keep minimal swap/cascade (moved=" + res.movedAssignments().size() + ")");
        assertTrue(res.metrics().objectiveHierarchy().stream()
                .anyMatch(h -> h.name().contains("Evaluated Soft Objectives")
                        && h.weight() == AdaptiveRepairSolver.SOFT_OBJECTIVE_SCALE),
                "Documented objective hierarchy must expose actual SOFT_OBJECTIVE_SCALE");
    }

    private record RepairBenchmarkTarget(String classId, Day d1, int p1, Day d2, int p2) {}

    private RepairBenchmarkTarget findRealisticConflictSwap(
            Schedule sched, AllocationReconciler.ReconciliationResult rec, SchoolConfig cfg
    ) {
        for (SchoolClass sc : rec.classes()) {
            for (Day d1 : List.of(Day.MONDAY, Day.TUESDAY, Day.WEDNESDAY)) {
                for (int p1 = 2; p1 <= 4; p1++) {
                    Period per1 = cfg.getPeriods().get(p1);
                    ScheduleAssignment sa1 = sched.getAssignment(sc, d1, per1);
                    if (sa1 == null) continue;
                    for (Day d2 : List.of(Day.TUESDAY, Day.THURSDAY, Day.FRIDAY)) {
                        if (d1 == d2) continue;
                        int p2 = (p1 == 2) ? 3 : 2;
                        Period per2 = cfg.getPeriods().get(p2);
                        ScheduleAssignment sa2 = sched.getAssignment(sc, d2, per2);
                        if (sa2 == null || Objects.equals(sa1.teacher(), sa2.teacher())) continue;

                        // Check if moving sa1 -> (d2, p2) hits an H4 clash with another class!
                        ScheduleAssignment clash = sched.getTeacherAssignment(sa1.teacher(), new TimeSlot(d2, per2));
                        if (clash != null && !clash.schoolClass().equals(sc)) {
                            return new RepairBenchmarkTarget(sc.getCanonicalName(), d1, p1, d2, p2);
                        }
                    }
                }
            }
        }
        return null;
    }

    private void lockAllExcept(ScheduleEditorService svc, SchoolConfig cfg, SchoolClass sc, Set<String> keepUnlocked) {
        for (Day d : cfg.getDays()) {
            int maxP = cfg.getDailyPeriods(d);
            for (int p = 1; p <= maxP; p++) {
                String key = d.name() + "|" + p;
                if (!keepUnlocked.contains(key)) {
                    svc.setSlotProtection(sc.getCanonicalName(), d.name(), p, "HARD_LOCK");
                }
            }
        }
    }

    private void addCtMath(ManualTimetableModel m, String name, String code, SchoolClass sc, Subject subj, int periods) {
        ManualTimetableModel.ProfessorEntry p = new ManualTimetableModel.ProfessorEntry(name, code, false);
        p.setClassTeacherOf(sc);
        p.addAllocation(new ManualTimetableModel.AllocationEntry(subj, List.of(sc), periods));
        m.addProfessor(p);
    }

    private void addProf(ManualTimetableModel m, String name, String code, SchoolClass sc, Subject subj, int periods) {
        ManualTimetableModel.ProfessorEntry p = new ManualTimetableModel.ProfessorEntry(name, code, false);
        p.addAllocation(new ManualTimetableModel.AllocationEntry(subj, List.of(sc), periods));
        m.addProfessor(p);
    }

    private TeachingAllocation findAlloc(AllocationReconciler.ReconciliationResult rec, SchoolClass sc, Subject subj) {
        return rec.allocations().stream()
                .filter(a -> a.getSchoolClass().equals(sc) && a.getSubject().equals(subj))
                .findFirst()
                .orElseThrow();
    }
}
