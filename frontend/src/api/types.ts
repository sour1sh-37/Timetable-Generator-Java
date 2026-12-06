export type BackendLifecycleState =
  | 'STARTING'
  | 'ONLINE'
  | 'SHUTTING_DOWN'
  | 'OFFLINE'
  | 'RECOVERING'
  | 'FAILED';

export interface BackendStatusDto {
  state: BackendLifecycleState;
  port: number;
  url: string;
  error?: string | null;
}

export interface JvmStats {
  version: string;
  vendor: string;
  pid: number;
  uptimeMs: number;
  availableProcessors: number;
  totalMemoryBytes: number;
  freeMemoryBytes: number;
  maxMemoryBytes: number;
}

export interface SolverInfo {
  engine: string;
  version: string;
  status: string;
  authoritative: boolean;
}

export interface HealthResponse {
  status: 'UP' | 'DOWN';
  service: string;
  apiVersion: string;
  port: number;
  timestamp: number;
  jvm: JvmStats;
  solver: SolverInfo;
}

export interface ConfigResponse {
  status: 'SUCCESS' | 'ERROR';
  configPath: string;
  loadedFromFile: boolean;
  schoolName: string;
  academicYear: string;
  days: string[];
  periodsPerDay: number;
  recessAfterPeriod: number;
  weeklyRequiredPeriodsPerClass: number;
  dailyPeriods: Record<string, number>;
  coreAcademicSubjects?: string[];
  activitySubjects?: string[];
  specialCurricularSubjects?: string[];
  labResources?: Record<string, string>;
  outputDir: string;
}

export interface WorkspaceDetection {
  isValid: boolean;
  folder: string | null;
  standardwiseFile: string | null;
  teacherwiseFile: string | null;
  classTeachersFile: string | null;
  constraintsFile: string | null;
  statusMessage: string;
  missingFiles: string[];
}

export interface WorkspaceDetectResponse {
  status: 'SUCCESS' | 'ERROR';
  detection: WorkspaceDetection;
}

export interface ModelPreset {
  loaded: boolean;
  name: string;
  startStandard: number;
  endStandard: number;
  standards: number[];
  divisions: Record<number, number>;
  totalClasses: number;
  totalSubjects: number;
  totalProfessors: number;
  weeklyRequiredPeriodsPerClass: number;
  recessAfterPeriod: number;
}

export interface ModelPresetResponse {
  status: 'SUCCESS' | 'ERROR';
  preset: ModelPreset;
}

export interface ModelValidateResponse {
  status: 'SUCCESS' | 'ERROR';
  isValid: boolean;
  statusMessage: string;
  missingFiles: string[];
}

// =========================================================================
// Phase 3 Solver & Studio Types
// =========================================================================

export type SolverState = 'IDLE' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';

export type SolverOutcomeClassification =
  | 'OPTIMAL'
  | 'FEASIBLE'
  | 'INFEASIBLE'
  | 'TIMEOUT'
  | 'UNKNOWN'
  | 'MODEL_INVALID'
  | 'INVALID_INPUT'
  | 'CANCELLED';

export interface SolverTelemetry {
  outcomeClassification: SolverOutcomeClassification | string;
  phase1Status: string | null;
  phase2Status: string | null;
  phase1WallTimeSeconds: number;
  phase2WallTimeSeconds: number;
  totalDurationSeconds: number;
  phase1Variables: number;
  phase1Constraints: number;
  phase2Variables: number;
  phase2Constraints: number;
  phase1Conflicts: number;
  phase1Branches: number;
  phase2Conflicts: number;
  phase2Branches: number;
  objectiveValue: number | null;
  bestObjectiveBound: number | null;
  optimalityGapPercent: number | null;
  modelValidationError: string | null;
}

export interface ConstraintDiagnosticItem {
  constraintId: string;
  constraintName: string;
  severity: 'ERROR' | 'WARNING' | 'INFO';
  affectedClass: string | null;
  affectedTeacher: string | null;
  affectedSubject: string | null;
  affectedDayPeriod: string | null;
  explanation: string;
  suggestedAction: string;
  source: string;
}

export interface InputValidationCheckItem {
  category: string;
  targetEntity: string;
  role: string;
  status: string;
  expected: string;
  actual: string;
  issueExplanation: string;
}

export interface ReconciliationDiscrepancyItem {
  severity: string;
  category: string;
  entity: string;
  description: string;
}

export interface SolverDiagnosticsReport {
  outcomeClassification: SolverOutcomeClassification | string;
  jobStatus: SolverState;
  summaryTitle: string;
  summaryExplanation: string;
  durationSeconds: number;
  diagnostics: ConstraintDiagnosticItem[];
  inputValidationChecks: InputValidationCheckItem[];
  reconciliationDiscrepancies: ReconciliationDiscrepancyItem[];
  telemetry: SolverTelemetry | null;
  assumptionCoreConstraints: string[];
  assumptionCoreNote: string | null;
  timestampMs: number;
}

export interface SolveDiagnosticsResponse {
  status: 'SUCCESS' | 'ERROR';
  available: boolean;
  jobStatus: SolverState;
  outcomeClassification: string | null;
  diagnostics: SolverDiagnosticsReport | null;
}

export interface SolverJobStatus {
  status: SolverState;
  jobId: string | null;
  step: number;
  totalSteps: number;
  percent: number;
  message: string;
  elapsedSeconds: number;
  isSuccess: boolean;
  error: string | null;
  outcomeClassification?: string | null;
  hasDiagnostics?: boolean;
}

export interface TeacherSummaryItem {
  code: string;
  name: string;
  totalWorkload: number;
  isFreeTeacher: boolean;
}

export interface OutputFilesPaths {
  excelPath: string | null;
  studentCsvPath: string | null;
  teacherCsvPath: string | null;
  pdfDir: string | null;
}

export interface ScheduleSummaryResponse {
  status: 'SUCCESS' | 'ERROR';
  available: boolean;
  isStale?: boolean;
  message?: string;
  solveTimeSeconds?: number;
  outcomeClassification?: string | null;
  telemetry?: SolverTelemetry | null;
  qualityIndex?: number;
  allHardConstraintsPassed?: boolean;
  totalHardViolations?: number;
  totalSoftPenalty?: number;
  totalClasses?: number;
  classes?: string[];
  totalTeachers?: number;
  teachers?: TeacherSummaryItem[];
  outputFiles?: OutputFilesPaths;
  revision?: number;
  exportsSynced?: boolean;
  exportSyncing?: boolean;
  dailyPeriods?: Record<string, number>;
  dayPeriodTimings?: Record<string, Record<string, string>>;
  dayRecessTimings?: Record<string, string>;
}

export type SubjectCategory = 'CORE_ACADEMIC' | 'ACTIVITY' | 'SPECIAL_CURRICULAR' | 'LAB' | 'OTHER';

export interface TimetableCell {
  mainText: string;
  subText: string;
  fullText: string;
  isRecess: boolean;
  isFree: boolean;
  category: SubjectCategory;
}

export interface TimetableGrid {
  title: string;
  subtitle: string;
  headers: string[];
  rowLabels: string[];
  cells: TimetableCell[][];
}

export interface ClassGridResponse {
  status: 'SUCCESS' | 'ERROR';
  classId: string;
  grid: TimetableGrid;
  revision?: number;
  dailyPeriods?: Record<string, number>;
  error?: string;
}

export interface TeacherGridResponse {
  status: 'SUCCESS' | 'ERROR';
  teacherCode: string;
  grid: TimetableGrid;
  revision?: number;
  dailyPeriods?: Record<string, number>;
  error?: string;
}

export type ObjectiveImplementationStatus =
  | 'IMPLEMENTED_AND_EVALUATED'
  | 'PARTIALLY_IMPLEMENTED'
  | 'NOT_IMPLEMENTED'
  | 'DISABLED';

export interface ConstraintCheckItem {
  constraintId: string;
  name: string;
  type: 'HARD' | 'SOFT';
  status: 'PASS' | 'FAIL' | 'OPTIMIZED' | 'NOT_EVALUATED' | 'DISABLED';
  violationCount: number;
  penaltyScore: number;
  details: string;
  implementationStatus?: ObjectiveImplementationStatus | string;
  activeInSolver?: boolean;
  definitionNote?: string | null;
}

export interface ViolationSlotTarget {
  day: string;
  dayEnum: string;
  period: number;
}

export interface ViolationDetailItem {
  constraintId: string;
  constraintName: string;
  severity: 'HARD' | 'SOFT';
  day: string;
  period: string;
  className: string;
  teacher: string;
  subject: string;
  resource: string;
  conflictingAssignments: string;
  reason: string;
  penaltyScore: number;
  affectedClassIds?: string[];
  affectedTeacherCodes?: string[];
  affectedSlots?: ViolationSlotTarget[];
}

export interface ScheduleValidationResult {
  allHardConstraintsPassed: boolean;
  totalHardViolations: number;
  totalSoftPenalty: number;
  overallQualityIndex: number;
  checks: ConstraintCheckItem[];
  violations: ViolationDetailItem[];
}

export interface ScheduleValidationResponse {
  status: 'SUCCESS' | 'ERROR';
  validation: ScheduleValidationResult;
  error?: string;
}

// =========================================================================
// School Setup & Inputs Workspace Types (Batch 1)
// =========================================================================

export interface SubjectSetupItem {
  code: string;
  name: string;
  category: 'CORE_ACADEMIC' | 'ACTIVITY' | 'SPECIAL_CURRICULAR';
  isLab: boolean;
  weeklyPeriods?: number;
}

export interface AllocationSetupItem {
  subjectCode: string;
  subjectName?: string;
  weeklyLectures: number;
  classes: string[];
}

export interface ProfessorSetupItem {
  code: string;
  name: string;
  freeTeacher: boolean;
  classTeacherOf: string | null;
  totalWorkload: number;
  allocations: AllocationSetupItem[];
}

export interface BellScheduleSetup {
  days: string[];
  periodsPerDay: number;
  weeklyRequiredPeriodsPerClass: number;
  recessAfterPeriod: number;
  dailyPeriods: Record<string, number>;
  recessOverrides: Record<string, number>;
  dailyRecessEnabled?: Record<string, boolean>;
  dailyRecessAfterPeriod?: Record<string, number>;
  dailyRecessDurations?: Record<string, number>;
  saturdayEnabled: boolean;
  schoolStartTime?: string;
  saturdayStartTime?: string;
  defaultPeriodDuration?: number;
  passingTime?: number;
  recessDuration?: number;
  shortBreakEnabled?: boolean;
  shortBreakAfterPeriod?: number;
  shortBreakDuration?: number;
  periodDurationOverrides?: Record<string, number>;
  periodTimeOverrides?: Record<string, string>;
  computedTimings?: {
    weekday?: Record<string, string>;
    saturday?: Record<string, string>;
    recessWeekday?: string;
    recessSaturday?: string;
  };
}

export interface HardConstraintConfig {
  id: string;
  name: string;
  description: string;
  mandatory: boolean;
  enabled: boolean;
  maxContinuousLectures?: number;
  maxConcurrentLabClasses?: number;
  prohibitedPeriod?: number;
  maxActivityPeriodsPerDay?: number;
}

export interface SoftConstraintConfig {
  id: string;
  name: string;
  description: string;
  enabled: boolean;
  weight: number;
  defaultWeight: number;
  implementationStatus?: ObjectiveImplementationStatus | string;
  activeInSolver?: boolean;
  canonicalDefinition?: string;
  hasDefinitionConflict?: boolean;
  specConflictNote?: string;
}

export interface ConstraintsSetupDto {
  hardConstraints: Record<string, HardConstraintConfig>;
  softConstraints: Record<string, SoftConstraintConfig>;
}

export interface ConstraintsResponse {
  status: 'SUCCESS' | 'ERROR';
  message?: string;
  error?: string;
  constraints: ConstraintsSetupDto;
}

export interface SetupModelDto {
  startStandard: number;
  endStandard: number;
  standardDivisions: Record<string, number>;
  classes: string[];
  subjects: SubjectSetupItem[];
  professors: ProfessorSetupItem[];
  bellSchedule: BellScheduleSetup;
  constraints?: ConstraintsSetupDto;
}

export interface SetupValidationDto {
  isValid: boolean;
  errors: string[];
  warnings: string[];
  notices: string[];
  totalAvailablePeriods: number;
  weeklyRequiredPeriods: number;
  totalClasses: number;
  totalProfessors: number;
  totalSubjects: number;
}

export interface SetupModelResponse {
  status: 'SUCCESS' | 'ERROR';
  message?: string;
  model: SetupModelDto;
  validation: SetupValidationDto;
}

export interface SetupValidateResponse {
  status: 'SUCCESS' | 'ERROR';
  validation: SetupValidationDto;
}

// =========================================================================
// Schedule Manual Editing Types (Batch 2)
// =========================================================================

export interface ScheduleEditSlot {
  day: string;
  period: number; // 1-indexed period number
}

export interface ScheduleEditRequest {
  classId: string;
  source: ScheduleEditSlot;
  target: ScheduleEditSlot;
  operation?: 'SWAP' | 'MOVE';
  expectedRevision?: number;
}

export interface EditSlotCoordinate {
  day: string;
  period: number;
  timing: string;
}

export interface EditAssignmentSummary {
  classId: string;
  classDisplayName: string;
  subject: string;
  subjectCategory: string;
  teacherCode: string;
  teacherName: string;
  allocationId: number | null;
  isFree: boolean;
}

export interface EditAffectedEntry {
  classId: string;
  day: string;
  period: number;
  timing: string;
  before: EditAssignmentSummary;
  after: EditAssignmentSummary;
}

export interface EditTeacherImpact {
  teacherCode: string;
  teacherName: string;
  dailyLoadsBefore: Record<string, number>;
  dailyLoadsAfter: Record<string, number>;
}

export interface EditSoftObjectiveImpact {
  constraintId: string;
  name: string;
  evaluated: boolean;
  penaltyBefore: number;
  penaltyAfter: number;
  penaltyDelta: number;
  note: string;
}

export interface EditPreview {
  classId: string;
  classDisplayName: string;
  operation: string;
  baseRevision: number;
  sourceLocation: EditSlotCoordinate;
  targetLocation: EditSlotCoordinate;
  originalSourceAssignment: EditAssignmentSummary;
  proposedSourceAssignment: EditAssignmentSummary;
  originalTargetAssignment: EditAssignmentSummary;
  proposedTargetAssignment: EditAssignmentSummary;
  affectedEntries: EditAffectedEntry[];
  affectedTeachers: EditTeacherImpact[];
  qualityBefore: number;
  qualityAfter: number;
  qualityDelta: number;
  softPenaltyBefore: number;
  softPenaltyAfter: number;
  softPenaltyDelta: number;
  hardViolationsBefore: number;
  hardViolationsAfter: number;
  softObjectiveImpacts: EditSoftObjectiveImpact[];
  newWarnings: string[];
  resolvedWarnings: string[];
  relevantExistingWarnings?: string[];
  otherExistingWarningsCount?: number;
}

export interface ScheduleEditValidateResponse {
  status: 'SUCCESS' | 'ERROR';
  isValid: boolean;
  hardViolations: number;
  errors: string[];
  warnings: string[];
  qualityScore: number;
  preview?: EditPreview;
}

export interface ScheduleEditApplyResponse {
  status: 'SUCCESS' | 'REJECTED' | 'CONFLICT' | 'ERROR';
  message?: string;
  error?: string;
  violations?: string[];
  qualityScore?: number;
  revision?: number;
  exportsSynced?: boolean;
  exportsPending?: boolean;
  preview?: EditPreview;
}

export type DestinationClassification =
  | 'SOURCE'
  | 'VALID'
  | 'VALID_WITH_WARNING'
  | 'VALID_WITH_PENALTY'
  | 'INVALID';

export interface DestinationEvaluation {
  day: string;
  period: number;
  timing: string;
  classification: DestinationClassification;
  isValid: boolean;
  hasSoftPenalty: boolean;
  hasWarnings: boolean;
  hardViolations: number;
  softPenaltyBefore: number;
  softPenaltyAfter: number;
  softPenaltyDelta: number;
  qualityScore: number;
  qualityDelta: number;
  currentAssignment: EditAssignmentSummary;
  errors: string[];
  warnings: string[];
  newWarnings: string[];
  summaryReason: string;
}

export interface DestinationsRequest {
  classId: string;
  source: ScheduleEditSlot;
}

export interface DestinationsResponse {
  status: 'SUCCESS' | 'CONFLICT' | 'ERROR';
  classId: string;
  classDisplayName: string;
  sourceLocation: EditSlotCoordinate;
  sourceAssignment: EditAssignmentSummary;
  revision: number;
  destinations: DestinationEvaluation[];
  error?: string;
}

export interface ReplacementSuggestion {
  rank: number;
  operation: 'SWAP' | 'MOVE';
  sourceLocation: EditSlotCoordinate;
  targetLocation: EditSlotCoordinate;
  proposedAssignmentAtSource: EditAssignmentSummary;
  movedSourceToTarget: EditAssignmentSummary;
  matchesContext: boolean;
  isValid: boolean;
  hardViolations: number;
  softPenaltyBefore: number;
  softPenaltyAfter: number;
  softPenaltyDelta: number;
  qualityBefore: number;
  qualityAfter: number;
  qualityDelta: number;
  warnings: string[];
  newWarnings: string[];
  resolvedWarnings: string[];
  reasons: string[];
  preview: EditPreview;
}

export interface SuggestionsRequest {
  classId: string;
  source: ScheduleEditSlot;
  preferredSubject?: string;
  preferredTeacherCode?: string;
  limit?: number;
}

export interface SuggestionsResponse {
  status: 'SUCCESS' | 'CONFLICT' | 'ERROR';
  classId: string;
  classDisplayName: string;
  sourceLocation: EditSlotCoordinate;
  sourceAssignment: EditAssignmentSummary;
  revision: number;
  totalEvaluatedCount: number;
  totalValidCount: number;
  rejectedCountsByRule: Record<string, number>;
  contextNotes: string[];
  suggestions: ReplacementSuggestion[];
  error?: string;
}

export interface ExportStatus {
  available: boolean;
  exportsSynced: boolean;
  syncing: boolean;
  currentRevision: number;
  exportedRevision: number;
  lastError: string | null;
}

export interface ExportStatusResponse {
  status: 'SUCCESS' | 'ERROR';
  message?: string;
  exportStatus: ExportStatus;
}

