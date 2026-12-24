import { apiGet, apiPost, apiPut } from '@/api/http';

const root = '/api/v1/creative/video-remakes';
const quiet = { headers: { 'X-Quiet-Request': 'true' } };

export interface RemakeCapability {
  ready: boolean;
  subscribed: boolean;
  balanceStatus?: 'SUFFICIENT' | 'LOW' | 'EMPTY';
  availablePoints?: number;
  kling4Available?: boolean;
  museAvailable?: boolean;
  modelProfile?: string;
  sourceMatchingAvailable?: boolean;
  sourceMatchingHd?: boolean;
  sourcePeopleSupported?: boolean;
  cardModelSupported?: boolean;
  cardFallbackSupported?: boolean;
  alternateCardSupported?: boolean;
  platformOverlaySupported?: boolean;
  productPeopleSupported?: boolean;
}

export interface RemakeVideoSpec {
  width: number;
  height: number;
  duration_seconds: number;
  template_driven?: boolean;
  remake_driven?: boolean;
}

export interface RemakeShot {
  role: string;
  duration: number;
  visual_prompt: string;
  narration: string;
  caption: string;
}

export interface RemakeSound {
  audio: string;
  reuseMusic?: boolean;
  reuseSinging?: boolean;
  reuseVoice?: boolean;
}

export interface RemakeTask {
  requestedSound?: RemakeSound;
  id: string;
  product: string;
  productImageUrls?: string[];
  phase: 'CREATING' | 'PLANNING' | 'REVIEW' | 'CONFIRMING' | 'SENDING' | 'GENERATING' | 'SUCCEEDED' | 'FAILED' | 'NEEDS_ATTENTION';
  stage?: string;
  issueSecond?: number | null;
  sourceIssue?: {
    subject: 'source' | 'gallery' | 'upload' | 'portrait';
    reason?: 'restricted_face' | 'content' | 'rights' | 'watermark' | 'fixed_logo' | 'uncertain' | null;
    image?: number | null;
  } | null;
  error?: string;
  auditIssues?: string[];
  auditWarnings?: string[];
  consistencyIssues?: string[];
  generationWarnings?: string[];
  shotRetries?: { shot: string; shotIndex: number; reason: string; status: string; replan?: string }[];
  progressSteps?: string[];
  createdAt: string;
  assetId?: string;
  plan?: { title?: string; shots?: RemakeShot[]; hook?: string; product_action?: string; script?: string; sound_summary?: string;
    adapted?: boolean; mode?: string; card_model?: boolean; generated_actor?: boolean; image_reshoot?: boolean;
    follow_scene?: boolean; scene_change?: 'full' | 'partial' | 'idea';
    restage_reason?: 'effects' | 'composition' | 'motion' | 'cast' | 'format';
    platform_overlay?: { method: 'local' | 'matched' | 'tail'; trimmed_seconds: number; reshoot?: number[][] } };
  videoUrl?: string;
  coverUrl?: string;
  adNotices?: string[];
  outputSpec?: RemakeVideoSpec;
  quote?: { points: number };
}

export interface RemakeInput {
  requestId: string;
  bindingId: string;
  awemeId: string;
  productId: string;
  referenceId: string;
  gallery?: { catalogUrls: string[]; uploadIds: string[]; cardModelUrl?: string; allowGeneratedActor?: boolean; allowAlternateCard?: boolean };
  portraitId?: string;
  portraitName?: string;
  portraitImageId?: string;
  rightsConfirmed: boolean;
  portraitTermsConfirmed: boolean;
  followSource: boolean;
  preserveSourcePeople?: boolean;
  productPeopleMode?: 'auto' | 'none' | 'card';
  remake?: RemakeSound & {
    processPlatformOverlay?: boolean;
    mode: string; orientation: string; instruction: string;
    start?: number; end?: number; seconds?: number; preview: false;
  };
}

export interface RemakeUpload {
  file: File;
  requestId: string;
  sha256?: string;
  uploadId?: string;
  nextChunk: number;
  assetId?: string;
}

export interface RemakeLinkImport {
  status?: 'ready' | 'downloading' | 'failed';
  preview?: string;
  assetId: string;
  durationSeconds: number;
  width: number;
  height: number;
  sourceUrl: string;
  sourcePlatform: string;
  downloadMethod: string;
}

export const getRemakeCapability = () => apiGet<RemakeCapability>(root + '/capability', quiet);
export const getRemakeEstimate = (params: { seconds: number; resolution: number; mode: string; audio: string }, signal: AbortSignal) =>
  apiGet<{ points: number | null }>(root + '/estimate', { ...quiet, params, signal });
export const listRemakes = () => apiGet<RemakeTask[]>(root, quiet);
export const getRemake = (id: string) => apiGet<RemakeTask>(root + '/' + encodeURIComponent(id), quiet);
export interface RemakeResumeQuote {
  checkpoint: string;
  retainedSeconds: number;
  remainingSeconds: number;
  totalSeconds: number;
  remainingImages: number;
  points: number;
  referenceRepair?: boolean;
}
export const getRemakeResumeQuote = (id: string) =>
  apiGet<RemakeResumeQuote>(root + '/' + encodeURIComponent(id) + '/resume-preview', quiet);
export const resumeRemake = (id: string, quote: RemakeResumeQuote) =>
  apiPost<RemakeTask>(root + '/' + encodeURIComponent(id) + '/resume',
    { checkpoint: quote.checkpoint, points: quote.points }, { ...quiet, timeout: 30000 });
export const createRemake = (body: RemakeInput, acknowledgedTaskId?: string) =>
  apiPost<RemakeTask>(acknowledgedTaskId ? `${root}?acknowledgedTaskId=${encodeURIComponent(acknowledgedTaskId)}` : root,
    body, { ...quiet, timeout: 60000 });
export const confirmTemplateRemake = (id: string, points: number, acceptSceneChange = false) =>
  apiPost<RemakeTask>(root + '/' + encodeURIComponent(id) + '/confirm',
    { accepted: true, points, ...(acceptSceneChange ? { acceptSceneChange: true } : {}) }, { ...quiet, timeout: 30000 });
export const saveRemake = (id: string) =>
  apiPost<{ assetId: string }>(root + '/' + encodeURIComponent(id) + '/save', null, { ...quiet, timeout: 90000 });

/** 服务端从链接下载并校验视频，返回与本地上传相同的参考素材资产。 */
export const importRemakeLink = (bindingId: string, requestId: string, url: string, engineDownload = false, rightsConfirmed = false) =>
  apiPost<RemakeLinkImport>(root + '/uploads/link', { requestId, url, engineDownload, rightsConfirmed },
    { ...quiet, params: { bindingId }, timeout: 180000 });

export const importRemakeLibrary = (bindingId: string, requestId: string, itemId: string, rightsConfirmed: boolean) =>
  apiPost<Pick<RemakeLinkImport, 'assetId' | 'durationSeconds' | 'width' | 'height'>>(root + '/uploads/library',
    { requestId, itemId, rightsConfirmed }, { ...quiet, params: { bindingId }, timeout: 180000 });

export async function uploadRemakeMedia(session: RemakeUpload, kind: 'video' | 'image', bindingId: string,
                                        progress: (percent: number) => void, signal?: AbortSignal) {
  if (session.assetId) return session.assetId;
  const { file, requestId } = session;
  const config = { ...quiet, signal, params: { bindingId }, timeout: 30000 };
  if (!session.sha256) {
    const digest = await crypto.subtle.digest('SHA-256', await file.arrayBuffer());
    session.sha256 = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
  }
  const { id, chunkBytes } = await apiPost<{ id: string; chunkBytes: number }>(root + '/uploads', {
    requestId, mediaType: kind, filename: file.name, size: file.size, sha256: session.sha256,
  }, config);
  if (session.uploadId !== id) session.nextChunk = 0;
  session.uploadId = id;
  if (!Number.isSafeInteger(chunkBytes) || chunkBytes <= 0) throw new Error('素材分片配置无效');
  const chunks = Math.ceil(file.size / chunkBytes);
  for (let index = session.nextChunk; index < chunks; index++) {
    const block = file.slice(index * chunkBytes, (index + 1) * chunkBytes);
    await apiPut(root + '/uploads/' + encodeURIComponent(id) + '/chunks/' + index, block, {
      ...config, headers: { ...quiet.headers, 'Content-Type': 'application/octet-stream' },
    });
    session.nextChunk = index + 1;
    progress(Math.floor(session.nextChunk * 100 / chunks));
  }
  const result = await apiPost<{ assetId: string }>(root + '/uploads/' + encodeURIComponent(id) + '/finish',
    null, { ...config, timeout: 160000 });
  session.assetId = result.assetId;
  return result.assetId;
}
