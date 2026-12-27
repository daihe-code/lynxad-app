"""Offline closure receipt regression. Build web first. All requests are intercepted."""
import json
import os
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import expect, sync_playwright

DIST = Path('dist').resolve()
SITE = 'https://local.test'
FLOW = SITE + '/accounts?tab=closure'
RESULT = SITE + '/account-closure-progress'
TAB_KEY = 'lynx.account-closure.receipt'
KEY = dict(id='11111111-2222-4333-8444-555555555555', receipt='a' * 64, userId='owner')
ME = dict(userId='owner', tenantId='tenant', memberRole='OWNER', nickname='测试用户',
          subscriptionStatus='ACTIVE', subscriptionPlanCode='P2', periodEnd='2099-01-01T00:00:00Z')


def check(browser, scenario):
    page = browser.new_page(service_workers='block')
    page.set_default_timeout(6000)
    logged_in = scenario in ('cancel', 'empty', 'other', 'submit', 'lost', 'stale', 'cancelled-current')
    key = dict(KEY, userId='different') if scenario == 'other' else KEY
    page.add_init_script(f"""
      if (!sessionStorage.seeded) {{
        sessionStorage.seeded = '1';
        sessionStorage.setItem('{TAB_KEY}', JSON.stringify({json.dumps(key)}));
        if ({json.dumps(logged_in)}) localStorage.setItem('lynx.token','fixture');
      }}
    """)
    errors, calls = [], []
    page.on('pageerror', lambda e: errors.append(str(e)))

    def saved():
        return page.evaluate('key => JSON.parse(sessionStorage.getItem(key))', TAB_KEY)

    def progress(status):
        return dict(id=KEY['id'], status=status, updatedAt='2026-12-01T00:00:00Z', approved=0, required=0)

    def respond(route):
        req = route.request
        url = urlparse(req.url)
        path = url.path
        if url.hostname != 'local.test':
            return route.abort()
        if '/api/' not in path:
            asset = (DIST / path.lstrip('/')).resolve()
            assert asset.is_relative_to(DIST)
            return route.fulfill(path=asset if asset.is_file() else DIST / 'index.html')
        action = path.split('/')[-1]
        calls.append(action)
        data = None
        if action == 'me':
            data = ME
        elif action == 'welcome':
            data = dict(acknowledged=True)
        elif path.endswith('/workspaces/current'):
            data = dict(name='个人服务', accountLimit=10, accountsUsed=0)
        elif action in ('accounts', 'notifications'):
            data = []
        elif action == 'closure-preview':
            data = dict(maskedPhone='138****0000', scopeRevision='scope', services=[], detachedBindings=0)
        elif action == 'current' and scenario in ('empty', 'other', 'cancel'):
            return route.fulfill(json=dict(code=0))
        elif action in ('current', 'start', 'send'):
            status = 'CANCELLED' if scenario == 'cancelled-current' else 'STARTED'
            data = dict(progress=progress(status), receipt=KEY['receipt'], codeExpiresAt=None)
            if action == 'send':
                data['codeExpiresAt'] = '2099-01-01T00:05:00Z'
        elif action == 'cancel':
            if calls.count('cancel') == 1:
                return route.fulfill(json=dict(code=409, message='取消未成功'))
        elif action == 'submit':
            if scenario == 'lost':
                return route.abort()
            data = progress('STALE' if scenario == 'stale' else 'COMPLETED')
        elif action == 'progress':
            assert req.headers['x-closure-receipt'] == KEY['receipt']
            if scenario == 'invalid':
                return route.fulfill(json=dict(code=403, message='注销进度凭证无效或已过期'))
            if scenario == 'retry' and calls.count('progress') == 1:
                return route.abort()
            data = progress(dict(cancelled='CANCELLED', expired='EXPIRED').get(scenario, 'COMPLETED'))
        else:
            errors.append(path)
        route.fulfill(json=dict(code=0, data=data))

    page.route('**/*', respond)
    if scenario == 'login':
        page.goto(SITE + '/login')
        page.locator('#code-phone').wait_for()
        expect(page.locator('a[href="/account-closure-progress"]')).to_have_count(0)
        assert 'progress' not in calls and saved() == KEY
    elif scenario in ('empty', 'other', 'cancelled-current', 'cancel'):
        page.goto(FLOW)
        next_step = page.get_by_role('button', name='下一步：验证本人')
        expect(next_step).to_be_visible()
        assert saved() == (key if scenario == 'other' else None)
        if scenario == 'cancel':
            next_step.click()
            cancel = page.get_by_role('button', name='取消申请')
            expect(cancel).to_be_visible()
            assert saved() is None
            # Simulate a pre-upgrade receipt when the server rejects cancellation.
            page.evaluate('([k,v]) => sessionStorage.setItem(k,JSON.stringify(v))', [TAB_KEY, KEY])
            cancel.click()
            expect(page.get_by_role('alert')).to_contain_text('取消未成功')
            assert saved() == KEY
            cancel.click()
            page.wait_for_url(SITE + '/accounts?tab=security')
            assert saved() is None
    elif scenario in ('submit', 'lost', 'stale'):
        page.goto(FLOW)
        page.get_by_role('button', name='发送验证码').click()
        page.get_by_placeholder('输入本人收到的 6 位验证码').fill('123456')
        assert saved() is None
        page.locator('form input[type=checkbox]').check()
        page.get_by_role('button', name='确认申请注销').click()
        if scenario == 'stale':
            expect(page.get_by_role('alert')).to_contain_text('请重新核对注销范围')
            assert saved() is None
            assert page.evaluate("localStorage.getItem('lynx.token')") == 'fixture'
        else:
            page.wait_for_url(RESULT)
            expect(page.locator('h1')).to_have_text('注销完成')
            assert saved() == KEY
            assert not page.evaluate("localStorage.getItem('lynx.token')")
            page.reload()
            expect(page.locator('h1')).to_have_text('注销完成')
        assert calls.count('submit') == 1
    else:
        page.goto(RESULT)
        refresh = page.get_by_role('button', name='刷新进度')
        if scenario == 'retry':
            expect(page.get_by_role('alert')).to_be_visible()
            assert saved() == KEY
            refresh.click()
            expect(page.locator('h1')).to_have_text('注销完成')
        else:
            message = dict(cancelled='你已取消注销申请', expired='申请已过期', invalid='凭证无效或已过期')
            expect(page.locator('main')).to_contain_text(message[scenario])
            assert saved() is None
            expect(refresh).to_have_count(0)
            page.reload()
            expect(page.get_by_role('alert')).to_contain_text('没有当前账号的有效进度凭证')
            assert calls.count('progress') == 1
    assert not errors, errors
    page.close()
    print(scenario, 'OK')


with sync_playwright() as p:
    assert (DIST / 'index.html').is_file()
    chrome = p.chromium.launch(headless=True, executable_path=os.getenv('BROWSER_EXECUTABLE'))
    for case in ('login', 'empty', 'other', 'cancelled-current', 'cancel', 'submit', 'lost', 'stale',
                 'cancelled', 'expired', 'invalid', 'retry'):
        check(chrome, case)
    chrome.close()
