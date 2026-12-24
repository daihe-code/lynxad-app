import { formatLedgerPoints, type PointLedgerItem } from '@/features/billing/pointLedger';

const units: Record<string, [string, string]> = {
  video: ['普通视频', '条'],
  video_second: ['普通视频', '秒'],
  remake_720p_second: ['720p 复刻', '秒'],
  remake_1080p_second: ['1080p 复刻', '秒'],
  image: ['图片', '张'],
  image_unit: ['图片计费', '单位'],
  native_image_text: ['图文', '套'],
  title: ['标题', '个'],
  product_analysis: ['深度分析', '次'],
};
export function ledgerItemLabel(item: PointLedgerItem) {
  if (item.unit === 'happywan_points') return 'HappyWan 视频（含实际参考输入） ' + formatLedgerPoints(item.points) + ' 积分';
  if (item.unit === 'narration') return '旁白语音合成 ' + formatLedgerPoints(item.points) + ' 积分';
  const [name, unit] = units[item.unit] ?? ['用量', '单位'];
  return `${name} ${item.quantity} ${unit} × ${formatLedgerPoints(item.unitPoints)} = ${formatLedgerPoints(item.points)} 积分`;
}
