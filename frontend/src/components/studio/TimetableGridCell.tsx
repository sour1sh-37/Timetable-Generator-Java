import React from 'react';
import { Lock, Shield } from 'lucide-react';
import type { DestinationEvaluation, ProtectionLevel, TimetableCell } from '../../api/types';
import type { ExperienceMode } from '../../utils/experienceMode';
import { formatDestinationDisplay, formatProtectionDisplay } from '../../utils/plainLanguage';

export interface TimetableGridCellProps {
  dayLabel: string;
  colIndex: number;
  cell: TimetableCell;
  periodNum: number | null;
  isHighlighted: boolean;
  isEditable: boolean;
  isSource: boolean;
  isTarget: boolean;
  protLevel: ProtectionLevel;
  destEval?: DestinationEvaluation;
  mode: ExperienceMode;
  onCellClick: (dayLabel: string, colIndex: number, cell: TimetableCell) => void;
}

export const TimetableGridCell: React.FC<TimetableGridCellProps> = React.memo(
  ({
    dayLabel,
    colIndex,
    cell,
    periodNum,
    isHighlighted,
    isEditable,
    isSource,
    isTarget,
    protLevel,
    destEval,
    mode,
    onCellClick,
  }) => {
    const isRecess = cell.isRecess;
    const isFree = cell.isFree;

    const destDisplay = destEval ? formatDestinationDisplay(destEval, mode) : null;
    const protDisplay = formatProtectionDisplay(protLevel, mode);

    let catClass = 'cell--core';
    if (isRecess) catClass = 'cell--recess';
    else if (isFree) catClass = 'cell--free';
    else if (cell.category === 'ACTIVITY') catClass = 'cell--activity';
    else if (cell.category === 'SPECIAL_CURRICULAR') catClass = 'cell--special';
    else if (cell.category === 'LAB') catClass = 'cell--lab';

    const protClass =
      protLevel === 'HARD_LOCK' ? 'is-hard-locked' : protLevel === 'PROTECTED' ? 'is-protected' : '';

    const tooltipText = destEval
      ? `${cell.fullText}\n${protDisplay.label}\n${destEval.summaryReason}`
      : isEditable
      ? `${cell.fullText}\n${protDisplay.label}\n(Click to select for editing or protection)`
      : cell.fullText;

    return (
      <td>
        <div
          className={`timetable-cell ${catClass} ${isHighlighted ? 'is-highlighted' : ''} ${
            isEditable ? 'is-editable' : ''
          } ${isRecess ? 'is-recess-locked' : ''} ${isSource ? 'is-source-selected' : ''} ${
            isTarget ? 'is-target-selected' : ''
          } ${destDisplay?.cellClass ?? ''} ${protClass}`}
          title={tooltipText}
          onClick={() => onCellClick(dayLabel, colIndex, cell)}
        >
          <span className="cell-main">{cell.mainText}</span>
          {cell.subText && <span className="cell-sub">{cell.subText}</span>}
          {protLevel === 'HARD_LOCK' && (
            <span className="cell-prot-badge is-hard-lock">
              <Lock size={9} /> {protDisplay.badgeLabel}
            </span>
          )}
          {protLevel === 'PROTECTED' && (
            <span className="cell-prot-badge is-protected">
              <Shield size={9} /> {protDisplay.badgeLabel}
            </span>
          )}
          {destDisplay?.pillText && (
            <span className={`cell-dest-pill ${destDisplay.pillKind}`}>{destDisplay.pillText}</span>
          )}
          {periodNum === null && null}
        </div>
      </td>
    );
  }
);
