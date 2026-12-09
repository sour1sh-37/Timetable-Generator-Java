import React, { useState, useCallback, useMemo } from 'react';
import {
  getStoredExperienceMode,
  saveExperienceMode,
  type ExperienceMode,
} from '../utils/experienceMode';
import {
  ExperienceModeContext,
  type ExperienceModeContextValue,
} from './experienceModeStore';

export const ExperienceModeProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [mode, setModeState] = useState<ExperienceMode>(() => getStoredExperienceMode());

  const setMode = useCallback((nextMode: ExperienceMode) => {
    setModeState(nextMode);
    saveExperienceMode(nextMode);
  }, []);

  const toggleMode = useCallback(() => {
    setModeState((prev) => {
      const next: ExperienceMode = prev === 'admin' ? 'advanced' : 'admin';
      saveExperienceMode(next);
      return next;
    });
  }, []);

  const value = useMemo<ExperienceModeContextValue>(
    () => ({
      mode,
      isAdminMode: mode === 'admin',
      isAdvancedMode: mode === 'advanced',
      setMode,
      toggleMode,
    }),
    [mode, setMode, toggleMode]
  );

  return <ExperienceModeContext.Provider value={value}>{children}</ExperienceModeContext.Provider>;
};
