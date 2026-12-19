import type { PointTaskRow, PointTaskStatus, PointTaskType, PointTimeBasis } from './pointTaskReportApi';

export const pointTypes: Record<PointTaskType,string> = { VIDEO:'视频',IMAGE:'图片',CAROUSEL:'图文',TITLE:'标题',REMAKE:'爆款复刻',RECOMMENDATION:'投流组合推荐',MONITOR:'盯盘模型分析',
  IMAGE_UNCLASSIFIED:'图片 / 图文（历史未区分）',OTHER:'未记录类型' };
export const pointStatuses: Record<PointTaskStatus,string> = { RUNNING:'生成中',REVIEW:'结果待核对',COMPLETED:'已完成',PARTIAL:'部分完成',
  RELEASED:'已释放预占',TIMEOUT_RELEASED:'超时释放，不再扣分',REFUNDED:'已退回' };
export const pointBasis: Record<PointTimeBasis,string> = { POSTED:'入账时间',SUBMITTED:'提交时间',UNKNOWN:'时间未记录' };
const asBeijing=new Intl.DateTimeFormat('sv-SE',{ timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',
  hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23' });
export function pointTaskTime(value?: string | null){const epoch=Date.parse(value??'');return Number.isFinite(epoch)?asBeijing.format(epoch):'';}
export const pointTaskTypes=(row: PointTaskRow)=>row.types.map(type=>pointTypes[type]).join('、');
export const pointTaskAccount=(row: PointTaskRow)=>row.bindingId?(row.account||'历史广告账户'):'未关联广告账户';
export function pointTasksCsv(rows: PointTaskRow[]){
  return [['任务编号','任务名称','广告账户','广告主 ID','绑定编号','使用人','使用人编号','任务类型','状态','筛选口径','筛选时间（北京时间）',
    '提交时间（北京时间）','入账时间（北京时间）','实际使用积分','暂占积分','退回 / 冲抵积分'],
  ...rows.map(row=>[row.taskKey,row.name,pointTaskAccount(row),row.advertiserId,row.bindingId,row.actor,row.actorId,
    pointTaskTypes(row),pointStatuses[row.status],pointBasis[row.basis],pointTaskTime(row.reportAt),pointTaskTime(row.submittedAt),
    pointTaskTime(row.postedAt),row.used,row.held,row.returned])];
}
