package com.sies.timetable;

import com.sies.timetable.config.SchoolConfig;
import com.sies.timetable.model.*;
import com.sies.timetable.reconciliation.AllocationReconciler;
import com.sies.timetable.service.ScheduleEditorService;
import com.sies.timetable.service.TimetableService;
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
 * Unit tests for Phase 1 ScheduleEditorService:
 * - Smart replacement suggestions & hard-constraint filtering
 * - Conflict-aware destination classifications
 * - Before-and-after previews & schedule immutability before apply
 * - Non-recess day (half-day Saturday) period resolution
 * - Concurrency locking & optimistic revision checks
 * - Decoupled async + explicit export synchronization
 */
public class ScheduleEditorServiceTest {

    @TempDir
    Path tempDir;

    private final List<ScheduleEditorService> servicesToClose = new ArrayList<>();

    @AfterEach
    public void cleanup() {
        for (ScheduleEditorService svc : servicesToClose) {
            svc.shutdown();
        }
        servicesToClose.clear();
    }

    private record Fixture(
            ScheduleEditorService service,
            SchoolConfig config,
            AllocationReconciler.ReconciliationResult recResult,
            SchoolClass classA,
            SchoolClass classB,
            Schedule initialSchedule
    ) {}

    private Fixture createTwoClassFixture() {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 2); // V-A, V-B

        for (Day d : Day.values()) {
            if (d == Day.SATURDAY) {
                model.setDailyPeriods(d, 5);
                model.setDailyRecessEnabled(d, false);
            } else {
                model.setDailyPeriods(d, 8);
                model.setDailyRecessEnabled(d, true);
            }
        }
        // 5 * 8 + 5 = 45 periods per class
        model.setWeeklyRequiredPeriodsPerClass(45);

        Subject math = new Subject("MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        Subject eng = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject hindi = new Subject("HINDI", SubjectCategory.CORE_ACADEMIC, false);
        Subject sci = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject social = new Subject("SOCIAL STUDIES", SubjectCategory.CORE_ACADEMIC, false);
        Subject marathi = new Subject("MARATHI", SubjectCategory.CORE_ACADEMIC, false);
        Subject pe = new Subject("PHYSICAL EDUCATION", SubjectCategory.ACTIVITY, false);
        model.addSubject(math);
        model.addSubject(eng);
        model.addSubject(hindi);
        model.addSubject(sci);
        model.addSubject(social);
        model.addSubject(marathi);
        model.addSubject(pe);

        List<SchoolClass> classes = model.getGeneratedClasses();
        SchoolClass classA = classes.get(0);
        SchoolClass classB = classes.get(1);

        // Class A: P1 every day (6) = T01 (CT Maths); Class B: P1 every day (6) = T02 (CT Maths)
        ManualTimetableModel.ProfessorEntry t01 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        t01.setClassTeacherOf(classA);
        t01.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classA), 6));
        model.addProfessor(t01);

        ManualTimetableModel.ProfessorEntry t02 = new ManualTimetableModel.ProfessorEntry("Teacher Two", "T02", false);
        t02.setClassTeacherOf(classB);
        t02.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(classB), 6));
        model.addProfessor(t02);

        // Shared teacher T_HIN teaches HINDI to BOTH classes (at P2 Mon/Wed/Fri for A, P2 Tue/Thu/Sat for B -> clash trap!)
        ManualTimetableModel.ProfessorEntry tHin = new ManualTimetableModel.ProfessorEntry("Hindi Teacher", "THN", false);
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(classA), 3));
        tHin.addAllocation(new ManualTimetableModel.AllocationEntry(hindi, List.of(classB), 3));
        model.addProfessor(tHin);

        // Distinct non-consecutive teachers for Class A and Class B across P2..P8 so H2/H4 are clean:
        // P2 (other 3 days) + P6 (6 total/week across non-adjacent periods): ENGLISH (9 periods/class)
        ManualTimetableModel.ProfessorEntry tEnA = new ManualTimetableModel.ProfessorEntry("English A", "TEA", false);
        tEnA.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(classA), 8));
        model.addProfessor(tEnA);

        ManualTimetableModel.ProfessorEntry tEnB = new ManualTimetableModel.ProfessorEntry("English B", "TEB", false);
        tEnB.addAllocation(new ManualTimetableModel.AllocationEntry(eng, List.of(classB), 8));
        model.addProfessor(tEnB);

        // P3 (6) + P7 (except Tue/Thu P7 in A & Mon/Thu P7 in B): SCIENCE (10/class) -> non-consecutive |3-7|=4
        ManualTimetableModel.ProfessorEntry tSciA = new ManualTimetableModel.ProfessorEntry("Science A", "TSA", false);
        tSciA.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(classA), 9));
        model.addProfessor(tSciA);

        ManualTimetableModel.ProfessorEntry tSciB = new ManualTimetableModel.ProfessorEntry("Science B", "TSB", false);
        tSciB.addAllocation(new ManualTimetableModel.AllocationEntry(sci, List.of(classB), 9));
        model.addProfessor(tSciB);

        // P4 (6) + P8 (Mon..Fri = 5): SOCIAL STUDIES (11 or 9) -> non-consecutive |4-8|=4
        ManualTimetableModel.ProfessorEntry tSocA = new ManualTimetableModel.ProfessorEntry("Social A", "TOA", false);
        tSocA.addAllocation(new ManualTimetableModel.AllocationEntry(social, List.of(classA), 11));
        model.addProfessor(tSocA);

        ManualTimetableModel.ProfessorEntry tSocB = new ManualTimetableModel.ProfessorEntry("Social B", "TOB", false);
        tSocB.addAllocation(new ManualTimetableModel.AllocationEntry(social, List.of(classB), 11));
        model.addProfessor(tSocB);

        // P5 (6 days): MARATHI (6 periods/class)
        ManualTimetableModel.ProfessorEntry tMarA = new ManualTimetableModel.ProfessorEntry("Marathi A", "TMA", false);
        tMarA.addAllocation(new ManualTimetableModel.AllocationEntry(marathi, List.of(classA), 6));
        model.addProfessor(tMarA);

        ManualTimetableModel.ProfessorEntry tMarB = new ManualTimetableModel.ProfessorEntry("Marathi B", "TMB", false);
        tMarB.addAllocation(new ManualTimetableModel.AllocationEntry(marathi, List.of(classB), 6));
        model.addProfessor(tMarB);

        // P7 on Tue/Thu for Class A (2), P7 on Mon/Wed for Class B (2): P.E. (no H6 P1, no H7 P5, no clash!)
        ManualTimetableModel.ProfessorEntry tPe = new ManualTimetableModel.ProfessorEntry("Coach PE", "TPE", false);
        tPe.addAllocation(new ManualTimetableModel.AllocationEntry(pe, List.of(classA), 2));
        tPe.addAllocation(new ManualTimetableModel.AllocationEntry(pe, List.of(classB), 2));
        model.addProfessor(tPe);

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setOutputDir(tempDir.toAbsolutePath().toString());
        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult(cfg);

        TeachingAllocation aMathA = findAlloc(recResult, classA, math);
        TeachingAllocation aMathB = findAlloc(recResult, classB, math);
        TeachingAllocation aHinA = findAlloc(recResult, classA, hindi);
        TeachingAllocation aHinB = findAlloc(recResult, classB, hindi);
        TeachingAllocation aEngA = findAlloc(recResult, classA, eng);
        TeachingAllocation aEngB = findAlloc(recResult, classB, eng);
        TeachingAllocation aSciA = findAlloc(recResult, classA, sci);
        TeachingAllocation aSciB = findAlloc(recResult, classB, sci);
        TeachingAllocation aSocA = findAlloc(recResult, classA, social);
        TeachingAllocation aSocB = findAlloc(recResult, classB, social);
        TeachingAllocation aMarA = findAlloc(recResult, classA, marathi);
        TeachingAllocation aMarB = findAlloc(recResult, classB, marathi);
        TeachingAllocation aPeA = findAlloc(recResult, classA, pe);
        TeachingAllocation aPeB = findAlloc(recResult, classB, pe);

        // Per-class weekly totals: 6 + 3 + 8 + 9 + 11 + 6 + 2 = 45 periods exact!
        List<ScheduleAssignment> assignments = new ArrayList<>();
        for (Day d : cfg.getDays()) {
            int maxP = cfg.getDailyPeriods(d);
            boolean mwf = (d == Day.MONDAY || d == Day.WEDNESDAY || d == Day.FRIDAY);
            for (int p = 1; p <= maxP; p++) {
                Period period = cfg.getPeriods().get(p);
                TimeSlot ts = new TimeSlot(d, period);
                TeachingAllocation pickA;
                TeachingAllocation pickB;

                switch (p) {
                    case 1 -> {
                        pickA = aMathA; // Class teacher A every day at P1
                        pickB = aMathB; // Class teacher B every day at P1
                    }
                    case 2 -> {
                        // THN teaches Class A on Mon/Wed/Fri, Class B on Tue/Thu/Sat (3 + 3)
                        // TEA/TEB fill the remaining 3 slots at P2
                        pickA = mwf ? aHinA : aEngA;
                        pickB = mwf ? aEngB : aHinB;
                    }
                    case 3 -> {
                        pickA = aSciA; // 6 periods (Tue/Thu/Sat P3) + 3 periods from P7 -> 9
                        pickB = aSciB;
                    }
                    case 4 -> {
                        pickA = aSocA; // 6 periods at P4 + 5 periods at P8 -> 11
                        pickB = aSocB;
                    }
                    case 5 -> {
                        pickA = aMarA; // 6 periods at P5
                        pickB = aMarB;
                    }
                    case 6 -> {
                        pickA = aEngA; // 5 periods at P6 (Mon..Fri) -> 3 + 5 = 8 total
                        pickB = aEngB;
                    }
                    case 7 -> {
                        // Class A P.E. on Tue/Thu; Class B P.E. on Mon/Wed (never P1, never P5, never clashing)
                        pickA = (d == Day.TUESDAY || d == Day.THURSDAY) ? aPeA : aSciA; // 2 PE, 3 Sci -> 6 + 3 = 9
                        pickB = (d == Day.MONDAY || d == Day.WEDNESDAY) ? aPeB : aSciB;
                    }
                    default -> {
                        // Period 8 (Mon..Fri)
                        pickA = aSocA; // 6 + 5 = 11 total
                        pickB = aSocB;
                    }
                }

                assignments.add(new ScheduleAssignment(classA, ts, pickA.getTeacher(), pickA.getSubject(), pickA));
                assignments.add(new ScheduleAssignment(classB, ts, pickB.getTeacher(), pickB.getSubject(), pickB));
            }
        }

        Schedule schedule = new Schedule(assignments);
        ScheduleValidator.ScheduleValidationResult valResult =
                ScheduleValidator.validate(schedule, recResult, cfg, Collections.emptyList());

        assertTrue(valResult.allHardConstraintsPassed(),
                "Fixture baseline schedule must be hard-constraint valid, got: " + valResult.getHardViolations());

        TimetableService.GenerationResult genResult = new TimetableService.GenerationResult(
                true, null, schedule, recResult, valResult, cfg,
                tempDir.toFile(),
                new File(tempDir.toFile(), "timetable.xlsx"),
                new File(tempDir.toFile(), "student_timetable.csv"),
                new File(tempDir.toFile(), "teacher_timetable.csv"),
                new File(tempDir.toFile(), "pdf"),
                0.5
        );

        ScheduleEditorService service = new ScheduleEditorService();
        servicesToClose.add(service);
        service.setLatestResult(genResult);
        return new Fixture(service, cfg, recResult, classA, classB, schedule);
    }

    private TeachingAllocation findAlloc(AllocationReconciler.ReconciliationResult rec, SchoolClass sc, Subject subj) {
        return rec.allocations().stream()
                .filter(a -> a.getSchoolClass().equals(sc) && a.getSubject().equals(subj))
                .findFirst().orElseThrow();
    }

    @Test
    public void testSuggestionsReturnOnlyValidRankedCandidatesAndFilterConflicts() {
        Fixture f = createTwoClassFixture();
        // Source = TUESDAY P7 (PHYSICAL EDUCATION in Class A)
        // Forbidden destinations include Period 1 (H6), Period 5 (H7), and Class B P.E. slots (Mon/Wed P7 -> H4/H8)
        ScheduleEditorService.SuggestionsOutcome outcome = f.service().suggestReplacements(
                f.classA().getCanonicalName(),
                "TUESDAY",
                7,
                "ENGLISH",
                null,
                25
        );

        assertEquals(f.classA().getCanonicalName(), outcome.classId());
        assertTrue(outcome.totalEvaluatedCount() > 0);
        assertTrue(outcome.totalValidCount() > 0);
        assertFalse(outcome.suggestions().isEmpty(), "Should suggest valid swap targets");
        assertTrue(outcome.rejectedCountsByRule().containsKey("H6")
                        || outcome.rejectedCountsByRule().containsKey("H7")
                        || outcome.rejectedCountsByRule().containsKey("H4"),
                "Conflicting swaps (H6/H7/H4) must be recorded in rejectedCountsByRule");

        for (ScheduleEditorService.ReplacementSuggestion s : outcome.suggestions()) {
            assertTrue(s.isValid(), "Suggestions must NEVER include hard-constraint-violating candidates");
            assertEquals(0, s.hardViolations());
            assertNotEquals(1, s.targetLocation().period(),
                    "Should never suggest moving P.E. into Period 1 (H6)");
            if (!"SATURDAY".equals(s.targetLocation().day())) {
                assertNotEquals(5, s.targetLocation().period(),
                        "Should never suggest moving P.E. immediately after recess into Period 5 (H7)");
            }
            assertFalse(s.reasons().isEmpty(), "Each suggestion must include plain-English explanation");
            assertNotNull(s.preview(), "Each suggestion must carry a full EditPreview");
        }
    }

    @Test
    public void testDestinationClassificationIdentifiesInvalidSourceAndValidSlots() {
        Fixture f = createTwoClassFixture();

        // Source = MONDAY P2 (THN teaches HINDI in Class A; on TUESDAY P2 THN teaches Class B -> Teacher Clash!)
        ScheduleEditorService.DestinationsOutcome outcome = f.service().evaluateDestinations(
                f.classA().getCanonicalName(), "MONDAY", 2
        );

        assertFalse(outcome.destinations().isEmpty());

        ScheduleEditorService.DestinationEvaluation monP2 = outcome.destinations().stream()
                .filter(d -> "MONDAY".equals(d.day()) && d.period() == 2)
                .findFirst().orElseThrow();
        assertEquals("SOURCE", monP2.classification());

        ScheduleEditorService.DestinationEvaluation tueP2 = outcome.destinations().stream()
                .filter(d -> "TUESDAY".equals(d.day()) && d.period() == 2)
                .findFirst().orElseThrow();
        assertEquals("INVALID", tueP2.classification(), "Swapping Mon P2 (THN in A) with Tue P2 (where THN is in B) causes H4 clash");
        assertFalse(tueP2.isValid());
        assertFalse(tueP2.errors().isEmpty());

        // Tuesday P7 is P.E., wait: swapping Mon P2 (HINDI) with Tue P7 (PE) puts PE into Mon P7... wait no it puts PE into Mon P2! Valid for PE!
        // Meanwhile swapping MONDAY P1 (CT Math T01) with MONDAY P2 violates H1 (Class Teacher P1)!
        ScheduleEditorService.DestinationEvaluation monP1 = outcome.destinations().stream()
                .filter(d -> "MONDAY".equals(d.day()) && d.period() == 1)
                .findFirst().orElseThrow();
        assertEquals("INVALID", monP1.classification(), "Moving Class Teacher T01 out of Period 1 violates H1");

        // Verify valid slots respect configured dailyPeriods (Saturday 1..5, never 6)
        assertTrue(outcome.destinations().stream().noneMatch(d -> "SATURDAY".equals(d.day()) && d.period() > 5),
                "Inactive half-day periods on Saturday (6..8) must not be offered as destinations");
    }

    @Test
    public void testPreviewImmutabilityBeforeApplyAndNonRecessDayEditing() {
        Fixture f = createTwoClassFixture();
        long initialRevision = f.service().getCurrentRevision();

        // Source = SATURDAY P3 (SCI in Class A, non-recess day)
        ScheduleEditorService.DestinationsOutcome satDests = f.service().evaluateDestinations(
                f.classA().getCanonicalName(), "SATURDAY", 3
        );
        ScheduleEditorService.DestinationEvaluation validDest = satDests.destinations().stream()
                .filter(d -> d.isValid() && !"SOURCE".equals(d.classification()))
                .findFirst().orElseThrow();

        String sourceSubjBefore = f.service().getLatestResult().schedule()
                .getAssignment(f.classA(), Day.SATURDAY, f.config().getPeriods().get(3))
                .subject().getName();

        ScheduleEditorService.EditValidationOutcome valOutcome = f.service().validateSwapEdit(
                f.classA().getCanonicalName(),
                "SATURDAY", 3,
                validDest.day(), validDest.period()
        );

        assertTrue(valOutcome.isValid());
        assertNotNull(valOutcome.preview());
        assertEquals(2, valOutcome.preview().affectedEntries().size());
        assertFalse(valOutcome.preview().affectedTeachers().isEmpty());
        assertFalse(valOutcome.preview().softObjectiveImpacts().isEmpty());
        assertEquals(initialRevision, f.service().getCurrentRevision(), "Validate MUST NOT increment revision");

        String sourceSubjAfterValidate = f.service().getLatestResult().schedule()
                .getAssignment(f.classA(), Day.SATURDAY, f.config().getPeriods().get(3))
                .subject().getName();
        assertEquals(sourceSubjBefore, sourceSubjAfterValidate, "Validate MUST NOT mutate committed schedule");

        // Saturday period 6 exceeds dailyPeriods(SATURDAY)=5 and must fail cleanly
        assertThrows(IllegalArgumentException.class, () ->
                f.service().validateSwapEdit(f.classA().getCanonicalName(), "SATURDAY", 6, "MONDAY", 3));
    }

    @Test
    public void testConcurrencyLockingAndRevisionConflict() {
        Fixture f = createTwoClassFixture();
        long rev = f.service().getCurrentRevision();

        ScheduleEditorService.DestinationEvaluation validDest = f.service()
                .evaluateDestinations(f.classA().getCanonicalName(), "SATURDAY", 3)
                .destinations().stream()
                .filter(d -> d.isValid() && !"SOURCE".equals(d.classification()))
                .findFirst().orElseThrow();

        // 1. Stale expectedRevision throws ConcurrentEditException (HTTP 409)
        assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                f.service().applySwapEdit(
                        f.classA().getCanonicalName(),
                        "SATURDAY", 3,
                        validDest.day(), validDest.period(),
                        rev + 99
                ));

        // 2. While generationInProgress is true, all editor reads/writes throw ConcurrentEditException
        f.service().setGenerationInProgress(true);
        try {
            assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                    f.service().validateSwapEdit(f.classA().getCanonicalName(), "SATURDAY", 3, validDest.day(), validDest.period()));
            assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                    f.service().evaluateDestinations(f.classA().getCanonicalName(), "SATURDAY", 3));
            assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                    f.service().suggestReplacements(f.classA().getCanonicalName(), "SATURDAY", 3, null, null, 10));
            assertThrows(ScheduleEditorService.ConcurrentEditException.class, () ->
                    f.service().applySwapEdit(f.classA().getCanonicalName(), "SATURDAY", 3, validDest.day(), validDest.period(), rev));
        } finally {
            f.service().setGenerationInProgress(false);
        }
    }

    @Test
    public void testDecoupledApplyAndExplicitExportSyncPersistsSwappedSlot() throws Exception {
        Fixture f = createTwoClassFixture();
        long rev = f.service().getCurrentRevision();

        String origSatP3Subj = f.service().getLatestResult().schedule()
                .getAssignment(f.classA(), Day.SATURDAY, f.config().getPeriods().get(3))
                .subject().getName();

        ScheduleEditorService.DestinationEvaluation validDest = f.service()
                .evaluateDestinations(f.classA().getCanonicalName(), "SATURDAY", 3)
                .destinations().stream()
                .filter(d -> d.isValid() && !"SOURCE".equals(d.classification())
                        && !d.currentAssignment().subject().equals(origSatP3Subj))
                .findFirst().orElseThrow();

        ScheduleEditorService.EditApplyOutcome applyOutcome = f.service().applySwapEdit(
                f.classA().getCanonicalName(),
                "SATURDAY", 3,
                validDest.day(), validDest.period(),
                rev
        );

        assertTrue(applyOutcome.accepted());
        assertEquals(rev + 1, applyOutcome.revision());
        assertTrue(applyOutcome.exportsPending(), "Apply should queue async export rather than blocking caller");

        String updatedSatP3Subj = f.service().getLatestResult().schedule()
                .getAssignment(f.classA(), Day.SATURDAY, f.config().getPeriods().get(3))
                .subject().getName();
        assertNotEquals(origSatP3Subj, updatedSatP3Subj);

        // Explicit sync ensures exports on disk reflect the committed edit
        ScheduleEditorService.ExportStatus exportStatus = f.service().syncExportsNow();
        assertTrue(exportStatus.exportsSynced());
        assertEquals(applyOutcome.revision(), exportStatus.exportedRevision());

        File studentCsv = new File(tempDir.toFile(), "student_timetable.csv");
        assertTrue(studentCsv.exists(), "student_timetable.csv should be written on export sync");
        String csvContent = Files.readString(studentCsv.toPath());
        assertTrue(csvContent.contains(updatedSatP3Subj), "Exported CSV must contain updated assignment");
    }

    @Test
    public void testUnevaluatedSoftObjectivesAndUnrelatedWarningAttribution() {
        Fixture f = createTwoClassFixture();
        // Create an unrelated pre-existing S2 consecutive-day warning in Class B ONLY (move Class B P.E. to Friday & Saturday)
        f.service().applySwapEdit(
                f.classB().getCanonicalName(),
                "MONDAY", 7,
                "FRIDAY", 7,
                f.service().getCurrentRevision()
        );
        f.service().applySwapEdit(
                f.classB().getCanonicalName(),
                "WEDNESDAY", 7,
                "SATURDAY", 4,
                f.service().getCurrentRevision()
        );
        ScheduleValidator.ScheduleValidationResult postPrepVal = f.service().getLatestResult().validationResult();
        assertTrue(postPrepVal.getSoftViolations().stream()
                .anyMatch(v -> "S2".equals(v.constraintId()) && v.className().contains("V/B")),
                "Pre-existing S2 warning should now exist on Class B (Friday & Saturday P.E.)");

        // Now evaluate a clean neutral/improving swap in Class A (between Saturday P3 & Saturday P4, or find a VALID destination)
        ScheduleEditorService.DestinationsOutcome destsA = f.service().evaluateDestinations(
                f.classA().getCanonicalName(), "SATURDAY", 3
        );
        ScheduleEditorService.DestinationEvaluation cleanDestA = destsA.destinations().stream()
                .filter(d -> "VALID".equals(d.classification()))
                .findFirst()
                .orElse(null);
        assertNotNull(cleanDestA,
                "Clean swaps in Class A must classify as VALID, not VALID_WITH_WARNING, despite unrelated Class B S2 warning");
        assertFalse(cleanDestA.hasWarnings());
        assertTrue(cleanDestA.newWarnings().isEmpty());

        ScheduleEditorService.EditValidationOutcome valA = f.service().validateSwapEdit(
                f.classA().getCanonicalName(),
                "SATURDAY", 3,
                cleanDestA.day(), cleanDestA.period()
        );
        assertTrue(valA.isValid());
        assertTrue(valA.warnings().isEmpty(),
                "Validation outcome warnings must attribute ONLY newly introduced warnings, not unrelated Class B warnings");
        assertTrue(valA.preview().newWarnings().isEmpty());
        assertTrue(valA.preview().otherExistingWarningsCount() >= 1,
                "Unrelated Class B warning must be counted in otherExistingWarningsCount, not attributed to Class A");

        // Verify S3, S5, S6 report NOT_EVALUATED in validator & evaluated=false in preview with 0 delta
        for (ScheduleValidator.ConstraintCheck chk : postPrepVal.checks()) {
            if ("S3".equals(chk.constraintId()) || "S5".equals(chk.constraintId()) || "S6".equals(chk.constraintId())) {
                assertEquals("NOT_EVALUATED", chk.status(),
                        "Stubbed constraint " + chk.constraintId() + " must not report OPTIMIZED");
                assertEquals(0, chk.penaltyScore());
            }
        }
        for (ScheduleEditorService.SoftObjectiveImpact imp : valA.preview().softObjectiveImpacts()) {
            if ("S3".equals(imp.constraintId()) || "S5".equals(imp.constraintId()) || "S6".equals(imp.constraintId())) {
                assertFalse(imp.evaluated(), imp.constraintId() + " must report evaluated=false");
                assertEquals(0, imp.penaltyBefore());
                assertEquals(0, imp.penaltyAfter());
                assertEquals(0, imp.penaltyDelta());
                assertTrue(imp.note().toLowerCase().contains("not scored"),
                        "Stub note should explicitly state objective is not scored");
            } else {
                assertTrue(imp.evaluated(), imp.constraintId() + " should report evaluated=true");
            }
        }
    }

    @Test
    public void testAuthoritativeTimingConsistencyAndNonRecessSaturdayGrid() {
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 1);
        model.setSchoolStartTime("07:30");
        model.setSaturdayStartTime("08:00");
        model.setDefaultPeriodDuration(35);
        model.setRecessDuration(20);
        model.setRecessAfterPeriod(4);
        for (Day d : Day.values()) {
            if (d == Day.SATURDAY) {
                model.setDailyPeriods(d, 5);
                model.setDailyRecessEnabled(d, false);
            } else {
                model.setDailyPeriods(d, 8);
                model.setDailyRecessEnabled(d, true);
            }
        }
        model.setWeeklyRequiredPeriodsPerClass(45);

        Subject math = new Subject("MATHEMATICS", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        SchoolClass sc = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry t01 = new ManualTimetableModel.ProfessorEntry("Teacher One", "T01", false);
        t01.setClassTeacherOf(sc);
        t01.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(sc), 45));
        model.addProfessor(t01);

        SchoolConfig cfg = model.buildSchoolConfig();
        Map<Integer, String> monTimings = cfg.computePeriodTimings(Day.MONDAY);
        Map<Integer, String> satTimings = cfg.computePeriodTimings(Day.SATURDAY);

        // Verify no stale 07:10 or 09:00-09:30 / 09:50-10:25 mismatch leaks into cfg.getPeriods()
        assertEquals("07:30 - 08:10", monTimings.get(1));
        assertEquals("09:20 - 09:55", monTimings.get(4));
        assertEquals("09:55 - 10:15", cfg.getRecessTiming(Day.MONDAY));
        assertEquals("10:15 - 10:50", monTimings.get(5));
        for (int p = 1; p <= 8; p++) {
            assertEquals(monTimings.get(p), cfg.getPeriods().get(p).getTiming(),
                    "SchoolConfig.getPeriods().get(" + p + ") must match authoritative computePeriodTimings(MONDAY)");
        }

        // Saturday has recess disabled & starts at 08:00 -> Period 5 starts immediately after Period 4 (no 20m gap)
        assertEquals("08:00 - 08:40", satTimings.get(1));
        assertEquals("09:50 - 10:25", satTimings.get(4));
        assertEquals("10:25 - 11:00", satTimings.get(5));
        assertEquals("", cfg.getRecessTiming(Day.SATURDAY));

        // Grid headers use the same authoritative timings and render NO BREAK on Saturday
        AllocationReconciler.ReconciliationResult recResult = model.toReconciliationResult(cfg);
        Schedule emptySched = new Schedule(Collections.emptyList());
        TimetableService.TimetableGrid grid = TimetableService.getClassGrid(emptySched, sc, recResult, cfg);
        assertTrue(grid.headers()[4].contains("09:20 - 09:55"), "Header P4 must show 09:20 - 09:55");
        assertTrue(grid.headers()[5].contains("09:55 - 10:15"), "Header RECESS must show 09:55 - 10:15");
        assertTrue(grid.headers()[6].contains("10:15 - 10:50"), "Header P5 must show 10:15 - 10:50");
        assertEquals("NO BREAK", grid.cells()[5][4].fullText(), "Saturday recess column must render NO BREAK");
    }

    @Test
    public void testSmartReplacementExcludesSelfAndNoOpsAndDeduplicatesCombinations() {
        // Build fixture explicitly containing SANSKRIT (3x/week) alongside other multi-period subjects
        ManualTimetableModel model = new ManualTimetableModel();
        model.setStandardsRange(5, 5);
        model.setDivisionCount(5, 1);
        for (Day d : Day.values()) {
            model.setDailyPeriods(d, d == Day.SATURDAY ? 4 : 8);
            model.setDailyRecessEnabled(d, d != Day.SATURDAY);
        }
        model.setWeeklyRequiredPeriodsPerClass(44);

        Subject math = new Subject("MATHS", SubjectCategory.CORE_ACADEMIC, false);
        Subject sanskrit = new Subject("SANSKRIT", SubjectCategory.CORE_ACADEMIC, false);
        Subject english = new Subject("ENGLISH", SubjectCategory.CORE_ACADEMIC, false);
        Subject science = new Subject("SCIENCE", SubjectCategory.CORE_ACADEMIC, false);
        Subject history = new Subject("HISTORY", SubjectCategory.CORE_ACADEMIC, false);
        model.addSubject(math);
        model.addSubject(sanskrit);
        model.addSubject(english);
        model.addSubject(science);
        model.addSubject(history);

        SchoolClass c5a = model.getGeneratedClasses().get(0);
        ManualTimetableModel.ProfessorEntry tCt = new ManualTimetableModel.ProfessorEntry("Prof CT", "TCT", false);
        tCt.setClassTeacherOf(c5a);
        tCt.addAllocation(new ManualTimetableModel.AllocationEntry(math, List.of(c5a), 11));
        ManualTimetableModel.ProfessorEntry tSan = new ManualTimetableModel.ProfessorEntry("Prof Sanskrit", "TSAN", false);
        tSan.addAllocation(new ManualTimetableModel.AllocationEntry(sanskrit, List.of(c5a), 3));
        ManualTimetableModel.ProfessorEntry tEng = new ManualTimetableModel.ProfessorEntry("Prof Eng", "TENG", false);
        tEng.addAllocation(new ManualTimetableModel.AllocationEntry(english, List.of(c5a), 10));
        ManualTimetableModel.ProfessorEntry tSci = new ManualTimetableModel.ProfessorEntry("Prof Sci", "TSCI", false);
        tSci.addAllocation(new ManualTimetableModel.AllocationEntry(science, List.of(c5a), 10));
        ManualTimetableModel.ProfessorEntry tHis = new ManualTimetableModel.ProfessorEntry("Prof His", "THIS", false);
        tHis.addAllocation(new ManualTimetableModel.AllocationEntry(history, List.of(c5a), 10));
        model.addProfessor(tCt);
        model.addProfessor(tSan);
        model.addProfessor(tEng);
        model.addProfessor(tSci);
        model.addProfessor(tHis);

        SchoolConfig cfg = model.getStructureConfig();
        cfg.setOutputDir(tempDir.toAbsolutePath().toString());
        AllocationReconciler.ReconciliationResult rec = model.toReconciliationResult(cfg);

        TeachingAllocation aMath = findAlloc(rec, c5a, math);
        TeachingAllocation aSan = findAlloc(rec, c5a, sanskrit);
        TeachingAllocation aEng = findAlloc(rec, c5a, english);
        TeachingAllocation aSci = findAlloc(rec, c5a, science);
        TeachingAllocation aHis = findAlloc(rec, c5a, history);

        // Place SANSKRIT at Mon P2, Wed P2, Fri P2; fill remaining 41 slots with exact allocation totals (44 total)
        List<ScheduleAssignment> assigns = new ArrayList<>();
        for (Day d : cfg.getDays()) {
            int maxP = cfg.getDailyPeriods(d);
            boolean mwf = (d == Day.MONDAY || d == Day.WEDNESDAY || d == Day.FRIDAY);
            for (int p = 1; p <= maxP; p++) {
                Period period = cfg.getPeriods().get(p);
                TimeSlot ts = new TimeSlot(d, period);
                TeachingAllocation pick = switch (p) {
                    case 1 -> aMath; // 6 periods
                    case 2 -> mwf ? aSan : aEng; // 3 San + 3 Eng
                    case 3 -> aSci; // 6 Sci
                    case 4 -> aHis; // 6 His
                    case 5 -> aEng; // 5 Eng (total 8)
                    case 6 -> (d == Day.FRIDAY) ? aHis : aSci; // 4 Sci (total 10) + 1 His (total 7)
                    case 7 -> {
                        if (d == Day.THURSDAY) yield aMath; // +1 Math (total 7)
                        if (d == Day.FRIDAY) yield aEng;    // +1 Eng (total 9)
                        yield aHis;                         // M/Tu/W = 3 His (total 10)
                    }
                    default -> (d == Day.THURSDAY) ? aEng : aMath; // Th P8 = 1 Eng (total 10), M/Tu/W/Fri P8 = 4 Math (total 11)
                };
                assigns.add(new ScheduleAssignment(c5a, ts, pick.getTeacher(), pick.getSubject(), pick));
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

        // 1. Default suggestions for MONDAY P2 (SANSKRIT) must NEVER recommend SANSKRIT (self/no-op)
        ScheduleEditorService.SuggestionsOutcome outcome = svc.suggestReplacements(
                c5a.getCanonicalName(), "MONDAY", 2, null, null, 20
        );
        assertFalse(outcome.suggestions().isEmpty());
        assertTrue(outcome.noOpExcludedCount() >= 2, "Other 2 SANSKRIT slots must be excluded as no-op self-swaps");
        assertTrue(outcome.duplicatesRemovedCount() > 0, "Duplicate multi-period combinations must be collapsed");
        assertNotEquals("SANSKRIT", outcome.suggestions().get(0).proposedAssignmentAtSource().subject(),
                "First suggestion for SANSKRIT must NEVER be SANSKRIT");

        Set<String> seenPairs = new HashSet<>();
        for (ScheduleEditorService.ReplacementSuggestion s : outcome.suggestions()) {
            assertTrue(s.isValid());
            assertNotEquals("SANSKRIT", s.proposedAssignmentAtSource().subject(),
                    "Self-assignment SANSKRIT must never appear in replacement suggestions");
            String pairKey = s.proposedAssignmentAtSource().subject() + "|" + s.proposedAssignmentAtSource().teacherCode();
            assertTrue(seenPairs.add(pairKey), "Duplicate suggestion combination detected: " + pairKey);
        }

        // 2. Even if user explicitly types SANSKRIT in filter, self-swaps remain excluded
        ScheduleEditorService.SuggestionsOutcome selfFilterOutcome = svc.suggestReplacements(
                c5a.getCanonicalName(), "MONDAY", 2, "SANSKRIT", null, 20
        );
        assertTrue(selfFilterOutcome.suggestions().stream()
                .noneMatch(s -> "SANSKRIT".equalsIgnoreCase(s.proposedAssignmentAtSource().subject())),
                "Self-filter must not re-admit identical SANSKRIT self-swap");

        // 3. Verify same deduplication/self-exclusion works generally for another subject (SCIENCE)
        ScheduleEditorService.SuggestionsOutcome sciOutcome = svc.suggestReplacements(
                c5a.getCanonicalName(), "MONDAY", 3, null, null, 20
        );
        assertTrue(sciOutcome.suggestions().stream()
                .noneMatch(s -> "SCIENCE".equalsIgnoreCase(s.proposedAssignmentAtSource().subject())),
                "Self-exclusion must work generically for any subject without hardcoded names");

        // 4. Destinations must mark identical SANSKRIT slots (Wed P2, Fri P2) as NO_OP
        ScheduleEditorService.DestinationsOutcome dests = svc.evaluateDestinations(c5a.getCanonicalName(), "MONDAY", 2);
        ScheduleEditorService.DestinationEvaluation wedP2 = dests.destinations().stream()
                .filter(d -> "WEDNESDAY".equals(d.day()) && d.period() == 2)
                .findFirst().orElseThrow();
        assertEquals("NO_OP", wedP2.classification());
        assertFalse(wedP2.isValid());
    }
}
