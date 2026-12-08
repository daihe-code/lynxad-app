import { computed } from 'vue';
import { useQuery } from '@tanstack/vue-query';
import { listWorkspaces, switchWorkspace } from './workspaceApi';
import { useUserStore } from '@/stores/user';

export function useAccountWorkspaces() {
  const user = useUserStore();
  const { data } = useQuery({
    queryKey: computed(() => ['account-workspaces',user.me?.userId,user.me?.tenantId]),
    queryFn: listWorkspaces,
    enabled: computed(() => !!user.me?.userId),
    staleTime: 60_000,
    retry: false,
  });
  const spaces = computed(() => data.value ?? []);
  const canSwitch = computed(() => spaces.value.length > 1);
  async function change(id: string, path = '/accounts?tab=workspace') {
    if (id === user.me?.tenantId || !spaces.value.some(space => space.tenantId === id)) return;
    const session = await switchWorkspace(id);
    localStorage.setItem('lynx.token',session.token);
    // A new workspace must not inherit query state or cached business data.
    window.location.assign(path);
  }
  return { spaces, canSwitch, change };
}
