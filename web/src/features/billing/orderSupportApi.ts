import { apiGet, apiPost } from '@/api/http';

export const supportKinds = {
  ORDER_HELP:'订单或权益问题', REFUND_REVIEW:'申请退款核对', SAME_SPEC_REDO:'申请同规格补做',
  EXTEND_VALIDITY:'申请有效期顺延', POINT_CORRECTION:'申请积分冲正核对',
} as const;
export const supportStatuses = {
  OPEN:'待受理', IN_REVIEW:'核对中', NEED_INFO:'待补充资料', PENDING_APPROVAL:'待复核', CLOSED:'已记录结论',
} as const;
export const supportOutcomes = {
  NO_ACTION:'已核对，无后续操作', REFUND_REVIEW_NEEDED:'需另走退款核对流程',
  COMPENSATION_APPROVED:'补偿审批已通过，未执行', COMPENSATION_REJECTED:'补偿审批未通过',
  COMPENSATION_EXECUTED:'补偿已执行',
} as const;
export const supportActions = {
  ACCEPT:'受理', REQUEST_INFO:'请用户补资料', PROPOSE_COMPENSATION:'提交补偿复核', APPROVE:'通过复核',
  REJECT:'驳回补偿', CLOSE_NO_ACTION:'仅记录核对结论', REFER_REFUND:'标记需另行退款核对',
  REOPEN_COMPENSATION:'重新核对补偿方案', EXECUTE_COMPENSATION:'执行已审批补偿', END_REDO_WAIT:'结束补做等待',
} as const;
export const supportEventLabel = (action: string) => ({ SUBMIT:'提交申请', REPLY:'补充资料', REDEEM_REDO:'领取补做', ...supportActions }[action as 'SUBMIT'|'REPLY'|'REDEEM_REDO'|SupportAction] || '记录处理');
export type SupportKind = keyof typeof supportKinds;
export type SupportStatus = keyof typeof supportStatuses;
export type SupportOutcome = keyof typeof supportOutcomes;
export type SupportAction = keyof typeof supportActions;
export interface SupportTicket {
  id:string; orderId:string; kind:SupportKind; taskKey?:string|null; status:SupportStatus; outcome?:SupportOutcome|null;
  version:number; createdAt:string; updatedAt:string;
}
export interface SupportEvent { version:number; side:'CUSTOMER'|'SUPPORT'; action:string; note:string; at:string }
export interface SupportCompensation {
  effect:'RESTORE_POINTS'|'EXTEND_BATCH'|'EXTEND_SUBSCRIPTION'|'SAME_SPEC_REDO';
  phase:'PROPOSED'|'APPROVED'|'REJECTED'|'EXECUTED'; points?:string|null;
  beforeEnd?:string|null; afterEnd?:string|null; incidentFrom?:string|null; incidentTo?:string|null; executedAt?:string|null;
  redoStatus?:keyof typeof supportRedoStatuses|null; redoType?:keyof typeof supportRedoTypes|null; redoSlot?:string|null;
  redoNeedsReview?:boolean; redoCanCheck?:boolean|null; redoCheckedAt?:string|null;
  redoCheckResult?:keyof typeof supportRedoCheckResults|null;
}
export const compensationNames:Record<SupportCompensation['effect'],string> = {
  RESTORE_POINTS:'原批次积分冲正',EXTEND_BATCH:'原充值积分有效期顺延',EXTEND_SUBSCRIPTION:'原套餐服务有效期顺延',
  SAME_SPEC_REDO:'同规格免积分补做',
};
export const supportRedoStatuses = {
  QUEUED:'等待补做', SENDING:'正在提交补做', VERIFYING:'提交待核对，不重复提交', RUNNING:'正在补做或准备素材',
  VERIFYING_RESULT:'交付结果待核对，不重新生成',
  SUCCEEDED:'补做完成，可在原计划草稿查看', FAILED:'补做未完成，原素材已保留',
  WAIT_CLOSED:'未确认交付，已结束等待，可继续编辑原草稿',
} as const;
export const supportRedoCheckResults = {
  NO_RECEIPT:'未查到原回执', NOT_CONFIRMED:'回执未能核实', RESULT_NOT_FOUND:'未找到对应修订结果',
  OUTPUT_PENDING:'修订已完成，交付素材尚无法核实', UNAVAILABLE:'暂无法查询原回执',
  ACCEPTED:'引擎确认已受理', ENGINE_ACTIVE:'引擎仍在处理', ENGINE_FAILED:'引擎确认原补做未完成',
  OUTPUT_FOUND:'已查到原单产物，仅记录本次核对',
} as const;
export const supportRedoTypes = { VIDEO:'视频', IMAGE:'商品卡片', CAROUSEL:'图文' } as const;
export interface SupportRedoChoice { id:string; productName:string; title:string; type:keyof typeof supportRedoTypes; slotId:string }
export interface CustomerSupportView { ticket:SupportTicket; events:SupportEvent[]; compensation?:SupportCompensation|null; redeemRedoUntil?:string }
const path = (order: string) => `/api/v1/billing/bills/orders/${encodeURIComponent(order)}/support`;
const config = (signal?:AbortSignal) => ({ headers:{ 'X-Quiet-Request':'true' },signal });
export const listOrderSupport = (order:string,signal?:AbortSignal) => apiGet<SupportTicket[]>(path(order),config(signal));
export const getOrderSupport = (order:string,id:string,signal?:AbortSignal) =>
  apiGet<CustomerSupportView>(`${path(order)}/${encodeURIComponent(id)}`,config(signal));
export const createOrderSupport = (order:string,body:{requestId:string; kind:SupportKind; taskKey?:string; message:string},signal?:AbortSignal) =>
  apiPost<CustomerSupportView>(path(order),body,config(signal));
export const replyOrderSupport = (order:string,ticket:SupportTicket,message:string,signal?:AbortSignal) =>
  apiPost<CustomerSupportView>(`${path(order)}/${encodeURIComponent(ticket.id)}/reply`,{version:ticket.version,message},config(signal));
export const redeemOrderRedo=(order:string,ticket:SupportTicket,signal?:AbortSignal)=>
  apiPost<CustomerSupportView>(`${path(order)}/${encodeURIComponent(ticket.id)}/redeem-redo`,{version:ticket.version},config(signal));
