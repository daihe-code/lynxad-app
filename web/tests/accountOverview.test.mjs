import assert from 'node:assert/strict';
import test from 'node:test';
import { accountServiceName, subscriptionEndLabel } from '../src/pages/accounts/accountFormat.ts';
import { accountNavigationForRole } from '../src/features/tenant/accountNavigation.ts';

test('个人服务显示本人昵称，昵称缺失时保留服务名，团队名不被昵称覆盖', () => {
  assert.equal(accountServiceName(false, '旧服务名', ' Sherry '), 'Sherry的个人服务');
  assert.equal(accountServiceName(false, '原服务名', ' '), '原服务名');
  assert.equal(accountServiceName(true, '经营团队', 'Sherry'), '经营团队');
  assert.equal(accountServiceName(false), '个人服务');
});

test('账户概览只在个人服务提示本人使用', () => {
  const description = team => accountNavigationForRole('OWNER', [], team).find(item => item.key === 'workspace').description;
  assert.match(description(false), /共用个人服务积分/);
  assert.match(description(true), /团队权益/);
});

test('订阅到期时间按北京时间显示，缺失或无效时不展示日期', () => {
  assert.equal(subscriptionEndLabel('2026-12-11T16:05:00Z'), '12月12日 00:05');
  assert.equal(subscriptionEndLabel(null), '');
  assert.equal(subscriptionEndLabel('invalid'), '');
});
