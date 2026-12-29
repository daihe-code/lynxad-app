export function accountServiceName(workspace?: string, nickname?: string) {
  const name = nickname?.trim();
  if (name === '用户' || name === '新用户' || (!name && workspace === '我的工作空间')) return '我的个人服务';
  if (name) return `${name}的个人服务`;
  return workspace?.trim() || '个人服务';
}

const subscriptionDate = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});
export function subscriptionEndLabel(raw?: string | null) {
  if (!raw || !Number.isFinite(Date.parse(raw))) return '';
  return subscriptionDate.format(new Date(raw));
}

export function date(raw?: string | null) {
  if (!raw) return '—';
  const d = new Date(raw);
  if (Number.isNaN(d.getTime())) return '—';
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}
export function time(raw?: string | null) {
  if (!raw) return '—';
  const d = new Date(raw);
  if (Number.isNaN(d.getTime())) return '—';
  return `${date(raw)} ${[d.getHours(), d.getMinutes(), d.getSeconds()].map(n => String(n).padStart(2, '0')).join(':')}`;
}
export function maskedPhone(raw?: string) { return raw?.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2') || '—'; }

const spendCurrency = new Intl.NumberFormat('zh-CN', {style:'currency',currency:'CNY'});
export function formatAccountSpend(cost?: number | null): string {
  return cost == null || !Number.isFinite(cost) ? '—' : spendCurrency.format(cost);
}

export function csvDownload(filename: string, rows: (string | number | null | undefined)[][]) {
  const csv = rows.map(row => row.map(value => {
    let cell = String(value ?? '');
    if (/^[\s]*[=+@-]/.test(cell)) cell = "'" + cell;
    return '"' + cell.replace(/"/g, '""') + '"';
  }).join(',')).join('\r\n');
  const url = URL.createObjectURL(new Blob(['\uFEFF' + csv], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a'); link.href = url; link.download = filename; link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
