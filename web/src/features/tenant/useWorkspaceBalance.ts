import { computed, type Ref } from 'vue';
import { useQuery } from '@tanstack/vue-query';
import { useUserStore } from '@/stores/user';
import { workspaceOverview } from './workspaceApi';

// The subscription summary and navigation pill must observe the same settlement refresh.
export function useWorkspaceBalance(enabled: Ref<boolean> | false) {
  const user = useUserStore();
  return useQuery({
    queryKey: computed(() => ['account-header-balance', user.me?.tenantId, user.me?.userId, user.me?.memberRole]),
    queryFn: ({ signal }) => workspaceOverview(signal),
    select: snapshot => snapshot.tenantId === user.me?.tenantId ? snapshot : undefined,
    enabled, staleTime: 60_000, retry: false,
  });
}
