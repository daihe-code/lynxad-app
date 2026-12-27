import { computed, type Ref } from 'vue';
import { useQuery } from '@tanstack/vue-query';
import { useUserStore } from '@/stores/user';
import { workspaceOverview } from './workspaceApi';

// The subscription summary and points details share the same balance after settlement.
export function useWorkspaceBalance(enabled: Ref<boolean> | false) {
  const user = useUserStore();
  return useQuery({
    queryKey: computed(() => ['account-header-balance', user.me?.tenantId, user.me?.userId, user.me?.memberRole]),
    queryFn: ({ signal }) => workspaceOverview(signal),
    select: snapshot => snapshot.tenantId === user.me?.tenantId ? snapshot : undefined,
    enabled, staleTime: 60_000, retry: false,
  });
}
