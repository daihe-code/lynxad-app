import { teamRoleLabel } from './accountNavigation.ts';
import type { Workspace, WorkspaceSwitchOption } from './workspaceApi';

type CurrentWorkspace = { tenantId?: string; teamWorkspace?: boolean; displayPlanName?: string };

export function workspaceSwitchRows(spaces: Workspace[], details: WorkspaceSwitchOption[], current?: CurrentWorkspace | null) {
  const byTenant = new Map(details.map(space => [space.tenantId, space]));
  const rows = spaces.map(space => {
    const selected = space.tenantId === current?.tenantId;
    const match = byTenant.get(space.tenantId);
    const detail = match?.membershipId === space.membershipId ? match : undefined;
    const isTeam = detail?.isTeam ?? (selected ? current?.teamWorkspace : undefined)
      ?? (space.role !== 'OWNER' ? true : undefined);
    const plan = detail?.displayPlanName || (selected ? current?.displayPlanName : '') || (isTeam === true ? '团队服务' : isTeam === false ? '个人服务' : '');
    const role = isTeam === true ? teamRoleLabel(space.role) : '';
    const limits = detail?.memberLimit != null && detail.accountLimit != null
      ? `${detail.memberLimit} 人 / ${detail.accountLimit} 账户` : '';
    return { ...space, selected, icon: isTeam === true ? 'users' : isTeam === false ? 'home' : 'grid',
      description: [plan, role === '—' ? '' : role, limits].filter(Boolean).join(' · ') };
  });
  return [...rows.filter(row => row.selected), ...rows.filter(row => !row.selected)];
}
