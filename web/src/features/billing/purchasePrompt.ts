import { ElMessageBox } from 'element-plus';
import type { Router } from 'vue-router';

let showing = false;
export async function promptPurchase(router: Router, feature: string) {
  if (showing) return;
  showing = true;
  try {
    await ElMessageBox.confirm(`请先购买或续订套餐，再使用「${feature}」。`, '需要开通套餐', {
      confirmButtonText: '查看套餐', cancelButtonText: '暂不购买',
    });
  } catch {
    return;
  } finally {
    showing = false;
  }
  await router.push('/subscription');
}
