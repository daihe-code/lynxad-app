import type { CreationState } from './creationApi.ts';
/** Refresh is an application freshness policy, not a claim about platform quote expiry. */
export function quoteNeedsRefresh(state: CreationState,budget:string,now=Date.now()) {
  if(state.smartBidType !== 'CONSERVATIVE')return false;
  const r=state.recommendations, rows=r?.budget?.estimate_trans_cost_list;
  if(!Array.isArray(rows)||!rows.some(row=>Number(row?.budget)===Number(budget)))return false;
  const timestamp=Date.parse(r?.fetchedAt || '');
  const ids=new Set(r?.productIds||[]);
  return r?.accountId!==state.accountId || r.awemeId!==state.awemeId || ids.size!==state.products.length || state.products.some(p=>!ids.has(p.qcProductId)) || !Number.isFinite(timestamp) || now-timestamp>300000 || timestamp>now+60000;
}

function publishScope(state: CreationState) {
  return JSON.stringify([state.planId,state.accountId,state.awemeId,state.products.map(p=>p.qcProductId),
    state.packageVersion,state.publishStatus,state.name,state.smartBidType,state.budget,state.roi2Goal,
    state.scheduleType,state.startDate,state.endDate,state.hideInAweme]);
}

/** Refresh the optional estimate within the user's existing publish action, never change the submitted settings. */
export async function preparePublishQuote(state: CreationState, refresh: () => Promise<CreationState>) {
  const budget=String(state.budget ?? '');
  if (state.publishRecovery!=='REFRESH_ESTIMATE' && !quoteNeedsRefresh(state,budget)) return state;
  const scope=publishScope(state);
  const updated=await refresh();
  if (publishScope(updated)!==scope) throw new Error('投放设置或素材已更新，请核对后再发布。');
  const estimate=updated.recommendations;
  if (!estimate || estimate.budgetError || estimate.budgetFromCache || estimate.budgetCode != null && estimate.budgetCode !== 0 ||
      ['AUTH_REQUIRED','RATE_LIMITED','UNAVAILABLE'].includes(estimate.budgetStatus || '') || quoteNeedsRefresh(updated,budget)) {
    throw new Error('平台预估暂未更新，预算和素材已保留，请稍后再发布。');
  }
  return updated;
}
