export const pointRechargePath = '/accounts?tab=recharge';
export const accountSecurityPath = '/accounts?tab=security';
export const accountLogsPath = '/accounts?tab=logs';

export function accountNavigationForRole(role?: string) {
  if (role && role !== 'OWNER') return [];
  const entry = (key: string,label: string,description: string,to: string,icon: string,sidebar = true) =>
    ({key,label,description,to,icon,sidebar});
  return [
    entry('workspace','账户概览','查看个人套餐、积分和广告账户。','/accounts?tab=workspace','home'),
    entry('billing','订阅与积分','选择适合你的套餐，查看账单与积分。','/subscription','note'),
    entry('oauth','广告账户与授权','管理本人绑定的广告账户和授权。','/accounts?tab=oauth','id-card'),
    entry('security','个人信息与安全','管理本人登录资料、安全设置与账号注销。',accountSecurityPath,'shield'),
    entry('closure','注销本人账号','确认注销影响并提交申请。','/accounts?tab=closure','shield',false),
    ...(role==='OWNER' ? [entry('recharge','积分充值','',pointRechargePath,'wallet',false)] : []),
    entry('workspace-tools','账户设置','管理客户分组和积分记录。','/accounts?tab=workspace-tools','folder',false),
    entry('info','企业与发票资料','管理企业核验与发票信息。','/accounts?tab=info','note',false),
    entry('logs','操作记录','查看账户操作记录。',accountLogsPath,'clock',false),
  ];
}
