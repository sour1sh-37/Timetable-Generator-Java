import { createContext, useContext } from 'react';
import type { ExperienceMode } from '../utils/experienceMode';

export interface ExperienceModeContextValue {
  mode: ExperienceMode;
  isAdminMode: boolean;
  isAdvancedMode: boolean;
  setMode: (nextMode: ExperienceMode) => void;
  toggleMode: () => void;
}

export const ExperienceModeContext = createContext<ExperienceModeContextValue>({
  mode: 'admin',
  isAdminMode: true,
  isAdvancedMode: false,
  setMode: () => undefined,
  toggleMode: () => undefined,
});

export function useExperienceMode(): ExperienceModeContextValue {
  return useContext(ExperienceModeContext);
}
