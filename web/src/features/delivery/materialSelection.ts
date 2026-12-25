import type { CreationMaterial } from './creationApi';
import { assetDateTime } from '../creative/assetDates.ts';

export const isGeneratedMaterial = (m: CreationMaterial) => m.source === 'LYNX' || !!m.engineMaterialId;
export function materialSourceLabel(m: CreationMaterial) {
  const origin = m.deliverySource === 'product_reference' ? '商品原图版' : isGeneratedMaterial(m) ? '智能生成' : '人工上传';
  return m.addedVia === 'LIBRARY' ? `${origin} · 来源素材库` : origin;
}

export function materialTimeLabel(m: CreationMaterial) {
  const generated = isGeneratedMaterial(m) && m.deliverySource !== 'product_reference';
  const time = generated && assetDateTime(m.generatedAt, '');
  if (time) return `生成时间：${time}`;
  const created = assetDateTime(m.assetCreatedAt, '');
  if (!created) return '';
  return `${isGeneratedMaterial(m) ? '入库时间' : '上传时间'}：${created}`;
}

export function materialSelectionAccepted(submitted: boolean, busy: boolean, error?: string) {
  // A successful add may reuse the existing row and keep the same revision.
  return submitted && !busy && !error;
}
