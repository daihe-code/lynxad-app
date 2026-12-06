export interface WorkspaceSubscription {
  subscriptionStatus?: string | null;
  periodStart?: string | null;
  periodEnd?: string | null;
}

export function workspaceUseAllowed(subscription?: WorkspaceSubscription | null, now = Date.now()): boolean {
  if (subscription?.subscriptionStatus !== 'ACTIVE' && subscription?.subscriptionStatus !== 'PENDING_DOWNGRADE') return false;
  const starts = Date.parse(subscription.periodStart || '');
  const ends = Date.parse(subscription.periodEnd || '');
  return now >= starts && now < ends;
}
