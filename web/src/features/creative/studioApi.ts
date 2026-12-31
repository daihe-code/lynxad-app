import { apiGet, apiPost } from '@/api/http';

const base = '/api/v1/creative/studio';
const quiet = { headers: { 'X-Quiet-Request': 'true' } };
export type StudioMode = 'original' | 'inspired' | 'custom';
export interface Brief {
  binding: string; aweme: string; productId: string; requestId: string; mode: StudioMode;
  caseId: string; instruction: string; seconds: number; rights: boolean;
}
export interface Reference { id: string; category: string; beats: { hook: string; product_role: string; ending: string } }
export interface Script { title: string; shots: { visual: string; seconds: number; voice: string }[] }
export interface Summary { id: string; name: string; phase: string; seconds: number; mode: StudioMode; created: number }
export interface Job extends Summary {
  facts?: string[]; ideas?: (Script & { angle: string; reason: string })[]; script?: Script;
  delivery?: { video_url: string; covers: string[] }; coverIndex?: number | null;
  saved?: boolean; settled?: number; ceiling?: number;
}
export interface Estimate { points: number; expires: number; approval: string }
const job = (id: string) => base + '/' + encodeURIComponent(id);
export const studio = {
  capability: () => apiGet<{ enabled: boolean }>(base + '/capability', quiet),
  history: (binding: string) => apiGet<{ items: Summary[] }>(base, { ...quiet, params: { binding } }),
  references: (binding: string) => apiGet<{ items: Reference[] }>(base + '/references', { ...quiet, params: { binding } }),
  start: (brief: Brief) => apiPost<{ id: string }>(base, brief, quiet),
  detail: (id: string) => apiGet<Job>(job(id), quiet),
  quote: (id: string, choice: number, script: Script) => apiPost<Estimate>(job(id) + '/quote', { choice, script }, quiet),
  confirm: (id: string, { points, approval }: Estimate) =>
    apiPost(job(id) + '/confirm', { points, approval, accepted: true }, quiet),
  cancel: (id: string) => apiPost(job(id) + '/cancel', {}, quiet),
  save: (id: string, cover: number) => apiPost(job(id) + '/save', {}, { ...quiet, timeout: 90000, params: { cover } }),
};
