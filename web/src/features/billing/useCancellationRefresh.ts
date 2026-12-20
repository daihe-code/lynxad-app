import { watch } from 'vue';
import { useUserStore } from '@/stores/user';
import type { OrderView } from './billingApi';
import { getBillOrder } from './paymentBillsApi';

// After the cashier closes, only read the persisted result. The worker owns gateway retries.
export function useCancellationRefresh(pendingId: () => string | undefined, terminal: (order: OrderView) => void) {
  const user = useUserStore();
  const principal = () => [user.me?.tenantId, user.me?.userId, user.me?.memberRole].join('/');
  const scope = principal();
  watch([pendingId, principal], ([id, current], _, onCleanup) => {
    if (!id || current !== scope) return;
    const request = new AbortController();
    let timer = window.setTimeout(read, 5000);
    onCleanup(() => { request.abort(); window.clearTimeout(timer); });
    async function read() {
      if (!id || request.signal.aborted || principal() !== scope) return;
      try {
        const order = await getBillOrder(id, request.signal);
        if (request.signal.aborted || principal() !== scope || pendingId() !== id) return;
        if (order.orderId === id && (order.status === 'CLOSED' || order.status === 'PAID')) {
          terminal(order);
          return;
        }
      } catch { /* The next read will pick up a completed cancellation. */ }
      if (!request.signal.aborted) timer = window.setTimeout(read, 10000);
    }
  }, { immediate: true });
}
