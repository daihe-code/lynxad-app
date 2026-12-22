export const pointRechargePath = '/accounts?tab=recharge';
export const accountSecurityPath = '/accounts?tab=security';
export const accountLogsPath = '/accounts?tab=logs';
export const accountTeamPath = '/accounts?tab=team';
export const canSuperviseTeam = (role?: string) => role === 'OWNER' || role === 'ADMIN';
export function teamMemberActions(actor: string|undefined, target: string, isSelf: boolean) {
  const manageable = !isSelf && target !== 'OWNER' && (actor === 'OWNER' || actor === 'ADMIN' && target === 'MEMBER');
  return {manageable,changeRole:manageable && actor==='OWNER',transfer:!isSelf && actor==='OWNER' && (target==='ADMIN'||target==='MEMBER')};
}
export const teamRoleLabel = (role?: string) => ({
  OWNER:'所有者', ADMIN:'管理员', MEMBER:'协作成员', FINANCE:'财务', OPERATOR:'运营', VIEWER:'查看者',
} as Record<string,string>)[role ?? ''] || '—';

export function accountNavigationForRole(role?: string, roles?: string[], team = true) {
  const manages = canSuperviseTeam(role);
  const personalView = team && !manages && role !== 'FINANCE';
  const commercial = !role || role === 'OWNER' || role === 'FINANCE' || roles?.includes('FINANCE');
  const entry = (key: string,label: string,description: string,to: string,icon: string,sidebar = true) =>
    ({key,label,description,to,icon,sidebar});
  return [
    entry('workspace',personalView?'我的账户概览':'账户概览',personalView?'自行绑定广告账户，在团队权益内开展投放。':team?'查看团队权益与本人业务，团队其他成员账户仅供管理查看。':'套餐供本人使用，多个广告账户共用个人服务积分。','/accounts?tab=workspace','home'),
    commercial ? entry('billing','订阅与积分','按素材用量、广告账户和协作人数，选择适合的方案。','/subscription','note')
      : entry('benefits','订阅与积分','查看当前套餐权益与权限范围内的积分使用。','/accounts?tab=benefits','note'),
    ...(!['FINANCE','VIEWER'].includes(role ?? '') ? [entry('oauth',personalView?'我的广告账户':'广告账户与授权',team && manages?'本人账户可投放；其他成员账户仅作业务查看与团队停服管理。':'自行绑定有权操作的广告账户，名额与积分归属当前服务。','/accounts?tab=oauth','id-card')] : []),
    ...(team && manages ? [entry('team','成员管理',role==='OWNER'?'所有者可直接管理或停用管理员，角色与状态分别记录。':'管理员可添加和管理协作成员。',accountTeamPath,'users')] : []),
    entry('security','个人信息与安全','管理本人登录资料、安全设置与账号注销。',accountSecurityPath,'shield'),
    entry('closure','注销本人账号','仅本人可以申请，所有者与管理员不能代其他成员注销。','/accounts?tab=closure','shield',false),
    ...(role==='OWNER' ? [entry('recharge','积分充值','',pointRechargePath,'wallet',false)] : []),
    entry('workspace-tools','工作空间设置','管理客户分组、绑定交接与工作空间服务。','/accounts?tab=workspace-tools','folder',false),
    entry('info','企业与发票资料','管理企业核验与发票信息。','/accounts?tab=info','note',false),
    entry('logs','操作记录','保留真实发起人、绑定成员和小灵执行主体，记录查看与操作的不同依据。',accountLogsPath,'clock',false),
  ];
}
