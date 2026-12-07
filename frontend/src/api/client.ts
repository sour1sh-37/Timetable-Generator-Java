import type {
  HealthResponse,
  ConfigResponse,
  WorkspaceDetectResponse,
  ModelPresetResponse,
  ModelValidateResponse,
  SolverJobStatus,
  SolveDiagnosticsResponse,
  ScheduleSummaryResponse,
  ClassGridResponse,
  TeacherGridResponse,
  ScheduleValidationResponse,
  SetupModelResponse,
  SetupValidateResponse,
  ScheduleEditRequest,
  ScheduleEditValidateResponse,
  ScheduleEditApplyResponse,
  DestinationsRequest,
  DestinationsResponse,
  SuggestionsRequest,
  SuggestionsResponse,
  ExportStatusResponse,
  BackendStatusDto,
  BackendLifecycleState,
  ConstraintsResponse,
  ConstraintsSetupDto,
  AnalyticsSummaryResponse,
  AnalyticsClassesResponse,
  AnalyticsTeachersResponse,
  AnalyticsSubjectsResponse,
  AnalyticsWorkloadResponse,
  ProtectionsResponse,
  SetProtectionRequest,
  RepairPreviewRequest,
  RepairPreviewResponse,
  RepairApplyResponse,
  RepairRejectResponse,
  RepairCancelResponse,
  HistoryActionResponse,
} from './types';

export class ApiError extends Error {
  readonly statusCode: number;
  readonly payload?: unknown;

  constructor(message: string, statusCode: number, payload?: unknown) {
    super(message);
    this.name = 'ApiError';
    this.statusCode = statusCode;
    this.payload = payload;
  }
}

export type { BackendLifecycleState, BackendStatusDto };

export const isTauriEnvironment = (): boolean => {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
};

export async function invokeTauriCommand<T>(command: string, args?: Record<string, unknown>): Promise<T> {
  if (!isTauriEnvironment()) {
    throw new Error('Desktop IPC bridge unavailable in browser mode.');
  }
  const { invoke } = await import('@tauri-apps/api/core');
  return invoke<T>(command, args);
}

export const DEFAULT_API_BASE_URL = 'http://127.0.0.1:8080';

export class TimetableApiClient {
  private baseUrl: string;

  constructor(baseUrl: string = DEFAULT_API_BASE_URL) {
    this.baseUrl = baseUrl.replace(/\/+$/, '');
  }

  setBaseUrl(url: string) {
    this.baseUrl = url.replace(/\/+$/, '');
  }

  getBaseUrl(): string {
    return this.baseUrl;
  }

  isTauriEnvironment(): boolean {
    return isTauriEnvironment();
  }

  private async request<T>(endpoint: string, options?: RequestInit, timeoutMs = 10000): Promise<T> {
    const url = `${this.baseUrl}${endpoint.startsWith('/') ? endpoint : `/${endpoint}`}`;
    const controller = new AbortController();
    const timeoutId = setTimeout(() => controller.abort(), timeoutMs);

    try {
      const response = await fetch(url, {
        ...options,
        signal: controller.signal,
        headers: {
          'Accept': 'application/json',
          'Content-Type': 'application/json',
          ...(options?.headers || {}),
        },
      });

      if (!response.ok) {
        let errMessage = `HTTP ${response.status} ${response.statusText}`;
        let errPayload: unknown;
        try {
          const errData = await response.json();
          errPayload = errData;
          if (errData?.error) errMessage = errData.error;
          else if (errData?.message) errMessage = errData.message;
        } catch {
          // ignore json parse error on non-json error responses
        }
        throw new ApiError(errMessage, response.status, errPayload);
      }

      return (await response.json()) as T;
    } catch (err: unknown) {
      if (err instanceof Error) {
        if (err.name === 'AbortError') {
          throw new Error(`Request to ${url} timed out after ${Math.round(timeoutMs / 1000)} seconds.`);
        }
        throw err;
      }
      throw new Error(String(err));
    } finally {
      clearTimeout(timeoutId);
    }
  }

  // Phase 1 Core Endpoints
  async getHealth(): Promise<HealthResponse> {
    return this.request<HealthResponse>('/api/health', { method: 'GET' });
  }

  async getConfig(configPath?: string): Promise<ConfigResponse> {
    const query = configPath ? `?path=${encodeURIComponent(configPath)}` : '';
    return this.request<ConfigResponse>(`/api/config${query}`, { method: 'GET' });
  }

  async detectWorkspace(targetPath?: string): Promise<WorkspaceDetectResponse> {
    return this.request<WorkspaceDetectResponse>('/api/workspace/detect', {
      method: 'POST',
      body: JSON.stringify(targetPath ? { path: targetPath } : {}),
    });
  }

  async getPreset(): Promise<ModelPresetResponse> {
    return this.request<ModelPresetResponse>('/api/model/preset', { method: 'GET' });
  }

  async validateModel(folder?: string): Promise<ModelValidateResponse> {
    return this.request<ModelValidateResponse>('/api/model/validate', {
      method: 'POST',
      body: JSON.stringify(folder ? { folder } : {}),
    });
  }

  async shutdown(): Promise<{ status: string; message: string }> {
    return this.request<{ status: string; message: string }>('/api/admin/shutdown', {
      method: 'POST',
    });
  }

  async startBackendProcess(): Promise<BackendStatusDto> {
    if (isTauriEnvironment()) {
      const res = await invokeTauriCommand<BackendStatusDto>('start_backend');
      this.setBaseUrl(res.url);
      return res;
    }
    // Browser fallback
    const health = await this.getHealth();
    return {
      state: 'ONLINE',
      port: health.port,
      url: this.baseUrl,
      error: null,
    };
  }

  async shutdownBackendProcess(): Promise<BackendStatusDto> {
    if (isTauriEnvironment()) {
      return invokeTauriCommand<BackendStatusDto>('shutdown_backend');
    }
    await this.shutdown();
    return {
      state: 'OFFLINE',
      port: 8080,
      url: this.baseUrl,
      error: null,
    };
  }

  async restartBackendProcess(): Promise<BackendStatusDto> {
    if (isTauriEnvironment()) {
      const res = await invokeTauriCommand<BackendStatusDto>('restart_backend');
      this.setBaseUrl(res.url);
      return res;
    }
    await this.shutdown();
    await new Promise((resolve) => setTimeout(resolve, 800));
    return this.startBackendProcess();
  }

  async getBackendLifecycleStatus(): Promise<BackendStatusDto> {
    if (isTauriEnvironment()) {
      return invokeTauriCommand<BackendStatusDto>('get_backend_status');
    }
    try {
      const health = await this.getHealth();
      return {
        state: 'ONLINE',
        port: health.port,
        url: this.baseUrl,
        error: null,
      };
    } catch {
      return {
        state: 'OFFLINE',
        port: 8080,
        url: this.baseUrl,
        error: 'Backend daemon offline',
      };
    }
  }

  // Phase 3 Solver & Studio Endpoints
  async startSolve(mode: 'preset' | 'workspace' = 'preset', folder?: string): Promise<{ status: string; jobId: string; message: string }> {
    return this.request<{ status: string; jobId: string; message: string }>('/api/solve/start', {
      method: 'POST',
      body: JSON.stringify({ mode, folder: folder || '.' }),
    });
  }

  async getSolveStatus(): Promise<SolverJobStatus> {
    return this.request<SolverJobStatus>('/api/solve/status', { method: 'GET' });
  }

  async getSolveDiagnostics(): Promise<SolveDiagnosticsResponse> {
    return this.request<SolveDiagnosticsResponse>('/api/solve/diagnostics', { method: 'GET' });
  }

  async cancelSolve(): Promise<{ status: string; message: string }> {
    return this.request<{ status: string; message: string }>('/api/solve/cancel', {
      method: 'POST',
    });
  }

  async getScheduleSummary(): Promise<ScheduleSummaryResponse> {
    return this.request<ScheduleSummaryResponse>('/api/schedule/summary', { method: 'GET' });
  }

  async getClassGrid(classId?: string): Promise<ClassGridResponse> {
    const query = classId ? `?id=${encodeURIComponent(classId)}` : '';
    return this.request<ClassGridResponse>(`/api/schedule/class${query}`, { method: 'GET' });
  }

  async getTeacherGrid(teacherCode?: string): Promise<TeacherGridResponse> {
    const query = teacherCode ? `?code=${encodeURIComponent(teacherCode)}` : '';
    return this.request<TeacherGridResponse>(`/api/schedule/teacher${query}`, { method: 'GET' });
  }

  async getValidationReport(): Promise<ScheduleValidationResponse> {
    return this.request<ScheduleValidationResponse>('/api/schedule/validation', { method: 'GET' });
  }

  getExportDownloadUrl(type: 'excel' | 'student_csv' | 'teacher_csv' | 'pdf', classId?: string): string {
    const classParam = classId ? `&class=${encodeURIComponent(classId)}` : '';
    return `${this.baseUrl}/api/export/download?type=${type}${classParam}`;
  }

  async downloadExportFile(
    type: 'excel' | 'student_csv' | 'teacher_csv' | 'pdf',
    classId?: string
  ): Promise<{ filename: string; size: number }> {
    const url = this.getExportDownloadUrl(type, classId);
    const response = await fetch(url);
    if (!response.ok) {
      let message = `Export download failed with status ${response.status} (${response.statusText})`;
      try {
        const json = await response.json();
        if (json.error) message = json.error;
        else if (json.message) message = json.message;
      } catch {
        const text = await response.text();
        if (text && text.trim().length > 0 && text.length < 300) {
          message = text.trim();
        }
      }
      throw new Error(message);
    }

    let filename = '';
    const disposition = response.headers.get('Content-Disposition') || response.headers.get('content-disposition');
    if (disposition) {
      const utf8Match = disposition.match(/filename\*=UTF-8''([^;]+)/i);
      if (utf8Match && utf8Match[1]) {
        filename = decodeURIComponent(utf8Match[1]);
      } else {
        const match = disposition.match(/filename="?([^";]+)"?/i);
        if (match && match[1]) {
          filename = match[1].trim();
        }
      }
    }

    if (!filename) {
      if (type === 'excel') filename = 'SIES_Master_Timetable.xlsx';
      else if (type === 'student_csv') filename = 'student_timetable.csv';
      else if (type === 'teacher_csv') filename = 'teacher_timetable.csv';
      else if (type === 'pdf') filename = `Class_${classId || 'Timetable'}.pdf`;
      else filename = 'download';
    }

    const blob = await response.blob();
    const blobUrl = window.URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = blobUrl;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    setTimeout(() => window.URL.revokeObjectURL(blobUrl), 1000);

    return { filename, size: blob.size };
  }

  async openOutputFolder(): Promise<{ status: string; opened: boolean; path: string; error?: string }> {
    return this.request<{ status: string; opened: boolean; path: string; error?: string }>('/api/export/open-folder', {
      method: 'POST',
    });
  }

  async getSetupModel(): Promise<SetupModelResponse> {
    return this.request<SetupModelResponse>('/api/setup/model', { method: 'GET' });
  }

  async updateSetupModel(payload: Partial<SetupModelResponse['model']>): Promise<SetupModelResponse> {
    return this.request<SetupModelResponse>('/api/setup/model', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async resetSetupModel(): Promise<SetupModelResponse> {
    return this.request<SetupModelResponse>('/api/setup/reset', { method: 'POST' });
  }

  async validateSetupModel(): Promise<SetupValidateResponse> {
    return this.request<SetupValidateResponse>('/api/setup/validate', { method: 'POST' });
  }

  async getConstraints(): Promise<ConstraintsResponse> {
    return this.request<ConstraintsResponse>('/api/constraints', { method: 'GET' });
  }

  async updateConstraints(payload: Partial<ConstraintsSetupDto>): Promise<ConstraintsResponse> {
    return this.request<ConstraintsResponse>('/api/constraints', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async validateScheduleEdit(payload: ScheduleEditRequest): Promise<ScheduleEditValidateResponse> {
    return this.request<ScheduleEditValidateResponse>('/api/schedule/edit/validate', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async applyScheduleEdit(payload: ScheduleEditRequest): Promise<ScheduleEditApplyResponse> {
    return this.request<ScheduleEditApplyResponse>('/api/schedule/edit/apply', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async evaluateEditDestinations(
    payload: DestinationsRequest,
    signal?: AbortSignal
  ): Promise<DestinationsResponse> {
    return this.request<DestinationsResponse>(
      '/api/schedule/edit/destinations',
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
        signal,
      },
      15000
    );
  }

  async getEditSuggestions(
    payload: SuggestionsRequest,
    signal?: AbortSignal
  ): Promise<SuggestionsResponse> {
    return this.request<SuggestionsResponse>(
      '/api/schedule/edit/suggestions',
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
        signal,
      },
      15000
    );
  }

  async getExportStatus(): Promise<ExportStatusResponse> {
    return this.request<ExportStatusResponse>('/api/export/status', { method: 'GET' });
  }

  async syncExports(): Promise<ExportStatusResponse> {
    return this.request<ExportStatusResponse>(
      '/api/export/sync',
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}',
      },
      60000
    );
  }

  async getAnalyticsSummary(): Promise<AnalyticsSummaryResponse> {
    return this.request<AnalyticsSummaryResponse>('/api/analytics/summary', { method: 'GET' });
  }

  async getAnalyticsClasses(classId?: string): Promise<AnalyticsClassesResponse> {
    const url = classId
      ? `/api/analytics/classes?id=${encodeURIComponent(classId)}`
      : '/api/analytics/classes';
    return this.request<AnalyticsClassesResponse>(url, { method: 'GET' });
  }

  async getAnalyticsTeachers(teacherCode?: string): Promise<AnalyticsTeachersResponse> {
    const url = teacherCode
      ? `/api/analytics/teachers?code=${encodeURIComponent(teacherCode)}`
      : '/api/analytics/teachers';
    return this.request<AnalyticsTeachersResponse>(url, { method: 'GET' });
  }

  async getAnalyticsSubjects(): Promise<AnalyticsSubjectsResponse> {
    return this.request<AnalyticsSubjectsResponse>('/api/analytics/subjects', { method: 'GET' });
  }

  async getAnalyticsWorkload(): Promise<AnalyticsWorkloadResponse> {
    return this.request<AnalyticsWorkloadResponse>('/api/analytics/workload', { method: 'GET' });
  }

  async getProtections(classId?: string): Promise<ProtectionsResponse> {
    const url = classId
      ? `/api/schedule/protections?classId=${encodeURIComponent(classId)}`
      : '/api/schedule/protections';
    return this.request<ProtectionsResponse>(url, { method: 'GET' });
  }

  async setSlotProtection(payload: SetProtectionRequest): Promise<ProtectionsResponse> {
    return this.request<ProtectionsResponse>('/api/schedule/protections', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async previewRepair(
    payload: RepairPreviewRequest,
    signal?: AbortSignal
  ): Promise<RepairPreviewResponse> {
    return this.request<RepairPreviewResponse>(
      '/api/schedule/repair/preview',
      {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
        signal,
      },
      35000
    );
  }

  async cancelRepair(): Promise<RepairCancelResponse> {
    return this.request<RepairCancelResponse>('/api/schedule/repair/cancel', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: '{}',
    });
  }

  async applyRepair(payload: {
    proposalId: string;
    expectedRevision?: number;
  }): Promise<RepairApplyResponse> {
    return this.request<RepairApplyResponse>('/api/schedule/repair/apply', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    });
  }

  async rejectRepair(proposalId?: string | null): Promise<RepairRejectResponse> {
    return this.request<RepairRejectResponse>('/api/schedule/repair/reject', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(proposalId ? { proposalId } : {}),
    });
  }

  async undoScheduleEdit(expectedRevision?: number): Promise<HistoryActionResponse> {
    return this.request<HistoryActionResponse>('/api/schedule/edit/undo', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(expectedRevision !== undefined ? { expectedRevision } : {}),
    });
  }

  async redoScheduleEdit(expectedRevision?: number): Promise<HistoryActionResponse> {
    return this.request<HistoryActionResponse>('/api/schedule/edit/redo', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(expectedRevision !== undefined ? { expectedRevision } : {}),
    });
  }
}

export const defaultClient = new TimetableApiClient();
