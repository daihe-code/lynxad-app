import type { AccountBinding } from './workspaceApi';

const states: Record<string,string> = {
  REVIEW_REQUIRED: '待核验', MEMBER_SUSPENDED: '已停服', HANDOFF_PENDING: '待交接',
  RELEASING: '解绑保护期', RELEASED: '已解绑',
};

export function serviceState(row:AccountBinding) {
  if (row.status !== 'ACTIVE') return states[row.status] ?? '待核验';
  return row.authorization_status === 'ACTIVE' && !row.grant_expired ? '服务中' : '待重新授权';
}

export function accountPath(row:Pick<AccountBinding,'platform'|'account_role'>) {
  if (row.platform === 'LOCAL') return '本地推';
  if (row.account_role === 'ADVERTISER') return '直投';
  if (row.account_role === 'AGENT' || row.account_role === 'PLATFORM_ROLE_AGENT') return '代理投放';
  if (row.account_role === 'PLATFORM_ROLE_SHOP_ACCOUNT') return '店铺授权';
  if (['CUSTOMER_ADMIN','PLATFORM_ROLE_CUSTOMER_ADMIN','PLATFORM_ROLE_ENTERPRISE_BP_ADMIN'].includes(row.account_role ?? '')) return '工作台授权';
  return '巨量千川';
}

export function canStopAccount(role:string | undefined, memberRole:string | undefined) {
  return !!memberRole && memberRole !== 'OWNER' && (role === 'OWNER' || role === 'ADMIN' && memberRole === 'MEMBER');
}

export function matchingAccounts(rows:AccountBinding[], search:string, path:string, holder:(b:AccountBinding)=>string) {
  const key=search.trim().toLowerCase();
  return rows.filter(b=>(!path || accountPath(b)===path) &&
    (!key || [b.account_name,b.advertiser_id,holder(b)].some(value=>value?.toLowerCase().includes(key))));
}
