import { PlanAction, RunStatus, TargetStatus } from '../../core/models';

export const ACTION_META: Record<PlanAction, { label: string; cls: string; icon: string; hint: string }> = {
  CREATE: { label: 'Create', cls: 'accent', icon: 'add_box', hint: 'The table is missing on the target' },
  ALTER: { label: 'Add columns', cls: 'info', icon: 'playlist_add', hint: 'Missing columns are added (nullable)' },
  RECREATE: {
    label: 'Drop & recreate',
    cls: 'danger',
    icon: 'delete_forever',
    hint: 'The table and its rows are dropped',
  },
  SKIP: { label: 'Skip', cls: '', icon: 'redo', hint: 'Differs, left as it is' },
  NONE: { label: 'Up to date', cls: 'success', icon: 'check_circle', hint: 'Nothing to change' },
};

export const TARGET_STATUS_LABEL: Record<TargetStatus, string> = {
  MISSING: 'missing on target',
  EXISTS_MATCH: 'exists, matches',
  EXISTS_DIFF: 'exists, differs',
};

export const RUN_STATUS_META: Record<RunStatus, { label: string; cls: string; icon: string }> = {
  SUCCESS: { label: 'Success', cls: 'success', icon: 'check_circle' },
  PARTIAL: { label: 'Partial', cls: 'warning', icon: 'warning' },
  FAILED: { label: 'Failed', cls: 'danger', icon: 'error' },
};
