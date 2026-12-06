import { apiGet } from '@/api/http';

export type PointTaskType = 'VIDEO' | 'IMAGE' | 'CAROUSEL' | 'TITLE' | 'REMAKE' | 'IMAGE_UNCLASSIFIED' | 'OTHER';
export type PointTaskStatus = 'RUNNING' | 'REVIEW' | 'COMPLETED' | 'PARTIAL' | 'RELEASED' | 'TIMEOUT_RELEASED' | 'REFUNDED';
export type PointTimeBasis = 'POSTED' | 'SUBMITTED' | 'UNKNOWN';
export interface PointTaskFilters { binding?: string; actor?: string; type?: PointTaskType; status?: PointTaskStatus; from?: string; to?: string }
export interface PointTaskRow {
  id: string; taskKey: string; name: string; bindingId?: string | null; account?: string | null; advertiserId?: string | null;
  actorId?: string | null; actor: string; types: PointTaskType[]; status: PointTaskStatus; basis: PointTimeBasis;
  reportAt?: string | null; submittedAt?: string | null; postedAt?: string | null; used: string; held: string; returned: string;
}
export interface PointTaskChoice { id: string; label: string; suffix?: string | null }
export interface PointTaskPage {
  items: PointTaskRow[]; totals: { count: number; used: string; held: string; returned: string };
  accounts: PointTaskChoice[]; actors: PointTaskChoice[]; ownOnly: boolean; page: number; pageSize: number;
}
const base='/api/v1/tenant/workspaces/current/points/tasks';
const headers={ 'X-Quiet-Request': 'true' };
export const readPointTasks = (filters: PointTaskFilters,page: number,signal?: AbortSignal) =>
  apiGet<PointTaskPage>(base,{ params:{ ...filters,page,pageSize:10 },signal,headers });
export const exportPointTasks = (filters: PointTaskFilters,signal?: AbortSignal) =>
  apiGet<PointTaskRow[]>(`${base}/export`,{ params:filters,signal,headers,readRetry:false });
