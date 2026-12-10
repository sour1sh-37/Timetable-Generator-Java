import type { ConstraintsSetupDto, SoftConstraintConfig } from '../api/types';
import { DEFAULT_CONSTRAINTS } from './constraintDefaults.ts';

export type UnifiedSoftObjectiveState = 'ACTIVE' | 'INACTIVE' | 'NOT_EVALUATED';

export function isImplementedSoftObjective(
  obj: Pick<SoftConstraintConfig, 'id' | 'implementationStatus'>
): boolean {
  return (
    obj.implementationStatus !== 'NOT_IMPLEMENTED' &&
    obj.id !== 'S3' &&
    obj.id !== 'S5' &&
    obj.id !== 'S6'
  );
}

export function resolveSoftObjectiveState(
  obj: Pick<SoftConstraintConfig, 'id' | 'enabled' | 'weight' | 'implementationStatus'>
): UnifiedSoftObjectiveState {
  if (!isImplementedSoftObjective(obj)) {
    return 'NOT_EVALUATED';
  }
  return obj.enabled && obj.weight > 0 ? 'ACTIVE' : 'INACTIVE';
}

export function mergeServerConstraints(
  serverConstraints?: Partial<ConstraintsSetupDto> | null
): ConstraintsSetupDto {
  const mergedSoft: Record<string, SoftConstraintConfig> = {};
  const sourceSoft = {
    ...DEFAULT_CONSTRAINTS.softConstraints,
    ...(serverConstraints?.softConstraints || {}),
  };
  for (const [key, item] of Object.entries(sourceSoft)) {
    const base = DEFAULT_CONSTRAINTS.softConstraints[key];
    const combined: SoftConstraintConfig = base ? { ...base, ...item } : item;
    if (!isImplementedSoftObjective(combined)) {
      mergedSoft[key] = {
        ...combined,
        enabled: false,
        weight: 0,
        implementationStatus: 'NOT_IMPLEMENTED',
        activeInSolver: false,
      };
    } else {
      mergedSoft[key] = {
        ...combined,
        implementationStatus:
          combined.enabled && combined.weight > 0
            ? 'IMPLEMENTED_AND_EVALUATED'
            : 'DISABLED',
        activeInSolver: Boolean(combined.enabled && combined.weight > 0),
      };
    }
  }
  return {
    hardConstraints: {
      ...DEFAULT_CONSTRAINTS.hardConstraints,
      ...(serverConstraints?.hardConstraints || {}),
    },
    softConstraints: mergedSoft,
  };
}

export function toggleSoftConstraintUpdate(
  current: ConstraintsSetupDto,
  id: string
): ConstraintsSetupDto | null {
  const target = current.softConstraints[id];
  if (!target || resolveSoftObjectiveState(target) === 'NOT_EVALUATED') {
    return null;
  }
  const nextEnabled = !target.enabled;
  const nextWeight =
    nextEnabled && target.weight <= 0
      ? target.defaultWeight > 0
        ? target.defaultWeight
        : 40
      : target.weight;
  const active = nextEnabled && nextWeight > 0;
  return {
    ...current,
    softConstraints: {
      ...current.softConstraints,
      [id]: {
        ...target,
        enabled: nextEnabled,
        weight: nextWeight,
        implementationStatus: active ? 'IMPLEMENTED_AND_EVALUATED' : 'DISABLED',
        activeInSolver: active,
      },
    },
  };
}

export function applySoftWeightUpdate(
  current: ConstraintsSetupDto,
  id: string,
  weight: number
): ConstraintsSetupDto | null {
  const target = current.softConstraints[id];
  if (!target || resolveSoftObjectiveState(target) === 'NOT_EVALUATED') {
    return null;
  }
  const clampedWeight = Math.max(0, Math.min(500, Math.round(Number.isFinite(weight) ? weight : 0)));
  const active = clampedWeight > 0;
  return {
    ...current,
    softConstraints: {
      ...current.softConstraints,
      [id]: {
        ...target,
        weight: clampedWeight,
        enabled: active,
        implementationStatus: active ? 'IMPLEMENTED_AND_EVALUATED' : 'DISABLED',
        activeInSolver: active,
      },
    },
  };
}

export function resetConstraintsToDefaults(): ConstraintsSetupDto {
  return mergeServerConstraints(JSON.parse(JSON.stringify(DEFAULT_CONSTRAINTS)));
}

export function countActiveSoftObjectives(constraints: ConstraintsSetupDto): number {
  return Object.values(constraints.softConstraints).filter(
    (c) => resolveSoftObjectiveState(c) === 'ACTIVE'
  ).length;
}

export function sumActiveSoftWeights(constraints: ConstraintsSetupDto): number {
  return Object.values(constraints.softConstraints)
    .filter((c) => resolveSoftObjectiveState(c) === 'ACTIVE')
    .reduce((sum, c) => sum + (c.weight || 0), 0);
}
