import { apiGet, apiPost } from '@/api/http';

const base = '/api/v1/creative/studio';
const quiet = { headers: { 'X-Quiet-Request': 'true' } };
export type StudioMode = 'clipcat' | 'original' | 'inspired' | 'custom';
export interface TemplateInfo {
  id: string; market: string; category: string; hook: string; format: string;
  seconds: number; url: string; detail: string;
}
export interface VisualPrompt {
  style: string; setting: string; pace: string; camera: string; light: string;
  shots: { time: string; type: string; scene: string }[];
}
export interface TemplateCard extends TemplateInfo { reason: string; zh: VisualPrompt; en: VisualPrompt }
export interface TemplateList {
  items: TemplateCard[]; total: number; count: number; revision: string;
  categories: Record<string, string>; formats: Record<string, string>;
}
export interface Brief {
  binding: string; aweme: string; productId: string; requestId: string; mode: StudioMode;
  caseId: string; instruction: string; rights: boolean;
}
export interface Reference { id: string; category: string; beats: { hook: string; product_role: string; ending: string } }
export interface Script { title: string; shots: { visual: string; seconds: number; voice: string }[] }
export interface Summary { id: string; name: string; phase: string; seconds: number | null; mode: StudioMode; created: number }
export interface Job extends Summary {
  template?: TemplateInfo;
  binding: string; aweme: string; productId: string;
  selection?: { choice: number; script: Script }; estimate?: Estimate;
  facts?: string[]; ideas?: (Script & { angle: string; reason: string })[]; script?: Script;
  delivery?: { video_url: string; covers: string[]; audit?: { visible_fraction: number; longest_absence: number } };
  coverIndex?: number | null; canRecheck?: boolean; billedSeconds?: number;
  saved?: boolean; settled?: number; ceiling?: number;
}
export interface DraftTarget {
  planId: string; planName: string; revision: number; productId: string;
  videoAssetId: string; coverAssetId: string; title: string; alreadyAdded: boolean;
}
export interface Estimate { points: number; expires: number; approval: string; seconds: number }
const job = (id: string) => base + '/' + encodeURIComponent(id);
export const studio = {
  templates: (params: { binding: string; aweme: string; productId: string; query: string; vertical: string;
    style: string; page: number }) => apiPost<TemplateList>(base + '/templates', params, quiet),
  capability: () => apiGet<{ enabled: boolean }>(base + '/capability', quiet),
  history: (binding: string) => apiGet<{ items: Summary[] }>(base, { ...quiet, params: { binding } }),
  references: (binding: string) => apiGet<{ items: Reference[] }>(base + '/references', { ...quiet, params: { binding } }),
  start: (brief: Brief) => apiPost<{ id: string }>(base, brief, quiet),
  detail: (id: string) => apiGet<Job>(job(id), quiet),
  quote: (id: string, choice: number, script: Script) => apiPost<Estimate>(job(id) + '/quote', { choice, script }, quiet),
  confirm: (id: string, { points, approval }: Estimate) =>
    apiPost(job(id) + '/confirm', { points, approval, accepted: true }, quiet),
  cancel: (id: string) => apiPost(job(id) + '/cancel', {}, quiet),
  recheck: (id: string) => apiPost(job(id) + '/recheck', {}, quiet),
  draft: (id: string) => apiGet<{ target?: DraftTarget | null }>(job(id) + '/draft', quiet),
  save: (id: string, cover: number) => apiPost(job(id) + '/save', {}, { ...quiet, timeout: 90000, params: { cover } }),
};
