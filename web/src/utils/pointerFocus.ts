const actionSelector = 'button, a[href], summary, [role="button"], [role="tab"], [role="option"], [role="radio"], [role="switch"]';
const navigationKeys = new Set([
  'Tab', 'Enter', ' ', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Home', 'End', 'PageUp', 'PageDown',
]);

// A shortcut can turn on :focus-visible without moving focus. Remember only
// the clicked action, not a global mode that could hide focus in other controls.
export function installPointerFocus(doc: Document) {
  let action: Element | null = null;

  function clear() {
    action?.removeAttribute('data-pointer-focus');
    action = null;
  }
  function pointerDown(event: PointerEvent) {
    if (event.button !== 0) return;
    clear();
    const target = event.target as Element | null;
    action = target?.closest?.(actionSelector) ?? null;
    action?.setAttribute('data-pointer-focus', '');
  }
  function focusIn(event: FocusEvent) {
    if (event.target !== action) clear();
  }
  function keyDown(event: KeyboardEvent) {
    if (action && navigationKeys.has(event.key)) clear();
  }

  doc.addEventListener('pointerdown', pointerDown, true);
  doc.addEventListener('focusin', focusIn, true);
  doc.addEventListener('keydown', keyDown, true);
  return () => {
    clear();
    doc.removeEventListener('pointerdown', pointerDown, true);
    doc.removeEventListener('focusin', focusIn, true);
    doc.removeEventListener('keydown', keyDown, true);
  };
}
