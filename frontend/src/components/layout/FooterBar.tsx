import type { HealthResponse, BackendLifecycleState } from '../../api/types';
import { useExperienceMode } from '../../context/experienceModeStore';
import pkg from '../../../package.json';
import './layout.css';

export interface FooterBarProps {
  health: HealthResponse | null;
  lifecycleState?: BackendLifecycleState;
  lastUpdated: Date | null;
}

export const FooterBar: React.FC<FooterBarProps> = ({ health, lifecycleState, lastUpdated }) => {
  const { isAdvancedMode } = useExperienceMode();
  const isOnline = Boolean(health?.status === 'UP');
  const isStarting = lifecycleState === 'STARTING' || lifecycleState === 'RECOVERING';
  const isStopping = lifecycleState === 'SHUTTING_DOWN';

  const statusLabel = isStarting
    ? 'Starting...'
    : isStopping
    ? 'Stopping...'
    : isOnline
    ? isAdvancedMode
      ? 'Scheduling Engine Ready'
      : 'Timetable System Ready'
    : isAdvancedMode
    ? 'Engine Offline'
    : 'Service Paused';

  const dotClass = isStarting || isStopping ? 'is-yellow' : isOnline ? 'is-green' : 'is-red';

  return (
    <footer className="app-footer" aria-label="Application status footer">
      <div className="app-footer__brand">
        <span>SIES High School &amp; Junior College • Academic Timetable Management • v{pkg.version}</span>
      </div>

      <div className="app-footer__telemetry">
        <span className="app-footer__item">
          <span className={`status-pill-dot ${dotClass}`} />
          <span>{statusLabel}</span>
        </span>
        <span className="app-footer__separator">•</span>
        <span className="app-footer__item">
          <span>Synced: {lastUpdated ? lastUpdated.toLocaleTimeString() : '—'}</span>
        </span>
      </div>
    </footer>
  );
};
