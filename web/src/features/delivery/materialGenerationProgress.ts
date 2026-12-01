type MaterialCount = Readonly<{ completed: number; total: number | null }>;

/** Use the exact same visible material counts as the caption, rather than engine phase hints. */
export function materialGenerationProgress(cards: readonly MaterialCount[], status: string, enginePercent: number) {
  const completed = cards.reduce((sum, card) => sum + card.completed, 0);
  const total = cards.every(card => card.total !== null)
    ? cards.reduce((sum, card) => sum + (card.total ?? 0), 0)
    : null;
  const fallback = Number.isFinite(enginePercent) ? Math.max(0, Math.round(enginePercent)) : 0;
  const counted = total !== null && total > 0 ? Math.round(100 * completed / total) : null;
  // Keep the prior count-based floor during sync, but reserve 100% for actual completion.
  const activePercent = status === 'IMPORTING' ? Math.max(fallback, counted ?? 0) : counted ?? fallback;
  return { completed, total, percent: status === 'SUCCEEDED' ? 100 : Math.max(0, Math.min(99, activePercent)) };
}
