import assert from 'node:assert/strict';
import test from 'node:test';
import { installPointerFocus } from '../src/utils/pointerFocus.ts';

function setup() {
  const handlers = new Map();
  const dispose = installPointerFocus({
    addEventListener: (type, handler) => handlers.set(type, handler),
    removeEventListener: type => handlers.delete(type),
  });
  const marked = new Set();
  const button = {
    setAttribute: name => marked.add(name),
    removeAttribute: name => marked.delete(name),
  };
  function click() {
    const icon = { closest: selector => selector.includes('button') ? button : null };
    handlers.get('pointerdown')({ target: icon, button: 0 });
    handlers.get('focusin')({ target: button });
  }
  return { handlers, dispose, click, button, marked: () => marked.has('data-pointer-focus') };
}

test('鼠标点中按钮内的图标，截图组合键和窗口恢复不改变焦点来源', () => {
  const { handlers, click, marked, button } = setup();
  click();
  for (const key of ['Meta', 'Shift', 's', 'PrintScreen', 'Control', 'Alt', 'a']) {
    handlers.get('keydown')({ key });
    assert.equal(marked(), true);
  }
  handlers.get('focusin')({ target: button });
  assert.equal(marked(), true);
});

test('键盘导航或激活控件时立即恢复焦点提示', () => {
  const { handlers, click, marked } = setup();
  for (const key of ['Tab', 'ArrowRight', 'Home', 'End', 'Enter', ' ']) {
    click();
    handlers.get('keydown')({ key });
    assert.equal(marked(), false);
  }
});

test('焦点移走、改点输入框或卸载应用时不残留标记', () => {
  const { handlers, click, marked, dispose } = setup();
  const input = { closest: () => null };
  click();
  handlers.get('focusin')({ target: input });
  assert.equal(marked(), false);
  click();
  handlers.get('pointerdown')({ target: input, button: 0 });
  assert.equal(marked(), false);
  click();
  dispose();
  assert.equal(marked(), false);
  assert.equal(handlers.size, 0);
});
