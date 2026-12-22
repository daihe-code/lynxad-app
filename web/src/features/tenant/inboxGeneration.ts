import type { InboxMessage } from './inboxApi';

export function generationNotice(item: InboxMessage) {
  if (!['CREATION_GENERATED', 'CREATION_EDIT_GENERATED'].includes(item.bizType || '')) return null;
  const produced = item.result?.produced ?? Number(item.body?.match(/(?:已产出|已生成)\s*(\d+)\s*条/)?.[1] ?? NaN);
  const planName = item.result?.planName || item.body?.match(/计划\s*[「\[]([^」\]]+)[」\]]/)?.[1] || '';
  const outcome = Number.isFinite(produced) && produced === 0 ? 'FAILED' : item.result?.outcome
    || (/新版本/.test(item.title) ? 'NEW_VERSION' : /部分|未完成/.test(item.title) ? 'PARTIAL' : /失败/.test(item.title) ? 'FAILED' : 'GENERATED');
  if (item.result?.operationId?.startsWith('addition:')) {
    const kind = item.result.materialType === 'VIDEO' ? '视频' : item.result.materialType === 'IMAGE' ? '商品卡图片' : '图文';
    const failed = outcome === 'FAILED';
    return { title: kind + (failed ? '生成失败' : '已生成'), planName, outcome, action: '查看素材结果',
      body: failed ? `本次未新增${kind}，已有素材不受影响。` : `新增${kind}已加入素材列表。` };
  }
  if (outcome === 'FAILED' && item.result?.operationId?.startsWith('revision:')) {
    return { title: '素材重新生成失败', planName, outcome, action: '查看原素材', body: '原素材已保留，可在原素材下查看失败原因。' };
  }
  const title = outcome === 'FAILED' ? '素材生成失败' : outcome === 'PARTIAL' ? '部分素材生成完成' : outcome === 'NEW_VERSION' ? '新版本已生成，待确认' : '素材生成完成';
  const body = outcome === 'FAILED' ? '本次未生成素材。'
    : outcome === 'PARTIAL' ? `已生成${Number.isFinite(produced) ? ` ${produced} 条` : '部分'}素材，部分素材生成失败。`
    : outcome === 'NEW_VERSION' ? '新素材已生成，请预览后确认使用。'
    : Number.isFinite(produced) ? `已生成 ${produced} 条素材，可查看本次结果。` : '素材已生成，可查看本次结果。';
  return { title, planName, body, outcome, action: outcome === 'NEW_VERSION' ? '查看新版本' : '查看素材结果' };
}

// The inbox is newest first. Once the latest result is read, never resurface an older failure.
export function unreadAdditionResults(inbox: InboxMessage[]) {
  const seen = new Set<string>();
  const results = new Map<string, { title: string; failed: boolean; item: InboxMessage }>();
  for (const item of inbox) {
    if (!item.bizId || seen.has(item.bizId)) continue;
    const operation = item.result?.operationId ?? '';
    const addition = operation.startsWith('addition:');
    if (!addition && !operation.startsWith('revision:') && item.result?.outcome !== 'NEW_VERSION') continue;
    const notice = generationNotice(item);
    if (!notice) continue;
    seen.add(item.bizId);
    // Additions stay in the inbox, but still supersede stale results for this plan.
    if (addition || !item.unread) continue;
    results.set(item.bizId, { title: notice.title, failed: notice.outcome === 'FAILED', item });
  }
  return results;
}

export function generationNoticeRoute(item: InboxMessage) {
  if (!generationNotice(item)) return null;
  const id = item.result?.creationPlanId || item.bizId;
  if (!id) return null;
  // Published composition drafts have a creation snapshot but no ad_plan row.
  return item.bizType === 'CREATION_EDIT_GENERATED'
    ? { path: '/campaigns/create', query: { draftId: id, step: '3', notice: item.id } }
    : { path: `/campaigns/${encodeURIComponent(id)}`, query: { step: '3', notice: item.id } };
}
