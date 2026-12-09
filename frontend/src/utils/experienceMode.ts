export type ExperienceMode = 'admin' | 'advanced';

export const EXPERIENCE_MODE_STORAGE_KEY = 'sies.experienceMode.v1';

export function normalizeExperienceMode(raw: string | null | undefined): ExperienceMode {
  return raw === 'advanced' ? 'advanced' : 'admin';
}

export function getStoredExperienceMode(): ExperienceMode {
  if (typeof window === 'undefined' || !window.localStorage) {
    return 'admin';
  }
  try {
    return normalizeExperienceMode(window.localStorage.getItem(EXPERIENCE_MODE_STORAGE_KEY));
  } catch {
    return 'admin';
  }
}

export function saveExperienceMode(mode: ExperienceMode): void {
  if (typeof window === 'undefined' || !window.localStorage) {
    return;
  }
  try {
    window.localStorage.setItem(EXPERIENCE_MODE_STORAGE_KEY, mode);
  } catch {
    // Ignore storage quota or sandbox errors
  }
}

export function getExperienceModeLabel(mode: ExperienceMode): string {
  return mode === 'advanced' ? 'Advanced Mode' : 'Administrator Mode';
}

export function getExperienceModeDescription(mode: ExperienceMode): string {
  return mode === 'advanced'
    ? 'Shows solver diagnostics, constraint IDs (H1–H10, S1–S6), penalty scores, and full lock controls.'
    : 'Default view with plain school scheduling language, guided editing, and clear conflict explanations.';
}
