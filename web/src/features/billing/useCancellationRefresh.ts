import { provide, ref, watch, type InjectionKey } from 'vue';
import { useUserStore } from '@/stores/user';
import type { OrderView } from './billingApi';
import { getBillOrder } from './paymentBillsApi';

// The first reconciliation runs immediately after commit. Never poll the gateway from the UI.
export function cancellationReadDelay(attempt: number) {
  return [500, 1000, 2000, 4000][attempt] ?? 10000;
}

type OrderHandler = (order: OrderView) => void;
export const recoverCancellation: InjectionKey<OrderHandler> = Symbol('recoverCancellation');

// The cashier can be dismissed after a lost reply. Hand off to the page, but do not label
// the order as cancelling until a read confirms the server actually received the request.
export function provideCancellationRecovery(accepted: OrderHandler, terminal: OrderHandler) {
  const subscription = ref<string>(), recharge = ref<string>();
  for (const id of [subscription, recharge]) {
    useCancellationRefresh(() => id.value, order => {
      id.value = undefined;
      terminal(order);
    }, order => {
      id.value = undefined;
      if (order) accepted(order);
    });
  }
  provide(recoverCancellation, order => {
    const id = order.type === 'POINT_RECHARGE' ? recharge : subscription;
    id.value = order.orderId;
  });
}

export function useCancellationRefresh(pendingId: () => string | undefined, terminal: OrderHandler, recoveryDone?: (order?: OrderView) => void) {
  const user = useUserStore();
  const principal = () => [user.me?.tenantId, user.me?.userId, user.me?.memberRole].join('/');
  const scope = principal();
  watch([pendingId, principal], ([id, current], _, onCleanup) => {
    if (!id || current !== scope) return;
    const request = new AbortController();
    let attempt = 0;
    let timer = window.setTimeout(read, cancellationReadDelay(attempt++));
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
        if (recoveryDone && order.orderId === id && order.cancellationRequested) {
          recoveryDone(order);
          return;
        }
      } catch { /* The next read will pick up a completed cancellation. */ }
      if (request.signal.aborted) return;
      // An unconfirmed POST may never have reached the server.
      if (recoveryDone && attempt >= 5) return recoveryDone();
      timer = window.setTimeout(read, cancellationReadDelay(attempt++));
    }
  }, { immediate: true });
}
