import assert from 'node:assert/strict';
import test from 'node:test';
import { annualSavings, benefitRows, catalogCardPrice, planPrice } from '../src/features/billing/subscriptionPresentation.ts';

const catalog = [
  ['P0',99,99,7500],['P1',899,799,20000],['P2',1999,1599,96000],['P3',5999,4999,408000],
  ['E1',2999,2499,120000],['E2',5999,4999,288000],['E3',11999,9999,600000],
].map(([code,standard,intro,monthlyPoints]) => ({
  code,version:'subscription-v4.1',standardMonthFen:standard*100,monthFen:intro*100,monthlyPoints,
  yearFen:code==='P0'?0:standard*1020,
}));
test('体验卡独立于包月及包年，首月价不参与年付折扣',()=>{
  assert.deepEqual(catalogCardPrice(catalog[0],'YEAR'),catalogCardPrice(catalog[0],'MONTH'));
  assert.equal(planPrice(catalog[0],'YEAR').unit,'/7天');
  assert.equal(annualSavings(catalog.slice(0,4)),15);
  assert.equal(annualSavings(catalog.slice(4)),15);
  assert.deepEqual(catalog.slice(1).map(s=>catalogCardPrice(s,'MONTH').headline),['¥799','¥1,599','¥4,999','¥2,499','¥4,999','¥9,999']);
  assert.deepEqual(catalog.slice(1).map(s=>catalogCardPrice(s,'YEAR').headline),['¥764.15','¥1,699.15','¥5,099.15','¥2,549.15','¥5,099.15','¥10,199.15']);
  const repeat=catalogCardPrice({...catalog[2],monthFen:199900},'MONTH');
  assert.equal(repeat.comparison,'');
  assert.doesNotMatch(JSON.stringify(repeat),/1,599|首购优惠/);
});
test('仅展示套餐权益与购买资格，不按内部单价折算素材数量',()=>{
  const rows=benefitRows('PERSONAL',catalog);
  assert.doesNotMatch(JSON.stringify(rows),/纯输出|独立图片|五图图文|约\d+[条套张]/);
  assert.equal(rows[0].values[0],'7,500 / 7天');
  assert.equal(rows.at(-1).values[0],'暂不开放');
  assert.equal(rows.at(-1).values[1],'有效订阅内支持');
  assert.doesNotMatch(JSON.stringify(benefitRows('TEAM',catalog.slice(4))),/客户空间|50秒/);
});
