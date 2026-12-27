"""Offline main-site login expiry regression. Build web first; never contacts a real API."""
import os
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
SITE = 'https://local.test'
MESSAGE = '登录已失效，请重新登录。'
ME = dict(userId='owner', tenantId='tenant', memberRole='OWNER', nickname='测试用户',
          subscriptionStatus='ACTIVE', subscriptionPlanCode='P2', periodEnd='2099-01-01T00:00:00Z')
INIT = """
if (!sessionStorage.seeded) {
  sessionStorage.seeded = '1';
  localStorage.setItem('lynx.token', 'fixture');
  sessionStorage.messages = '[]';
}
new MutationObserver(records => {
  for (const record of records) for (const el of record.addedNodes) {
    if (el.matches?.('.el-message'))
      sessionStorage.messages = JSON.stringify([...JSON.parse(sessionStorage.messages), el.textContent.trim()]);
  }
}).observe(document, {childList:true, subtree:true});
"""


def check(browser, scenario):
    page = browser.new_page(service_workers='block')
    page.set_default_timeout(6000)
    page.add_init_script(INIT)
    calls, errors, pending = [], [], []
    page.on('pageerror', lambda e: errors.append(str(e)))

    def respond(route):
        req = route.request
        u = urlparse(req.url)
        path = u.path
        if u.hostname != 'local.test':
            return route.abort()
        if '/api/' not in path:
            asset = (DIST / path.lstrip('/')).resolve()
            assert asset.is_relative_to(DIST)
            return route.fulfill(path=asset if asset.is_file() else DIST / 'index.html')

        auth = req.headers.get('authorization')
        calls.append((path, auth))
        if scenario == 'initial' and path.endswith('/me') and auth == 'Bearer fixture':
            return route.fulfill(status=401, body='expired')
        if scenario == 'parallel' and path.endswith(('/notifications', '/workspaces/current')):
            pending.append(route)
            if len(pending) == 2:
                for response in pending:
                    response.fulfill(json=dict(code=401, message='未登录'))
            return
        if path.endswith('/notifications') and scenario == 'quiet':
            assert req.headers.get('x-quiet-request') == 'true'
            return route.fulfill(json=dict(code=401, message='未登录'))
        if scenario == 'platform' and path.endswith('/workspaces/current'):
            return route.fulfill(status=401, json=dict(code=40102, message='授权失效'))
        result = None
        if scenario == 'manual' and path.endswith('/auth/logout'):
            return route.fulfill(status=401, body='already signed out')
        if path.endswith('/auth/sms/login'):
            result = dict(token='fresh')
        elif path.endswith('/me'):
            result = ME
        elif path.endswith('/welcome'):
            result = dict(acknowledged=auth != 'Bearer fresh')
        elif path.endswith('/workspaces/current'):
            result = dict(name='个人服务', accountLimit=10, accountsUsed=0)
        elif path.endswith(('/current/accounts', '/notifications')):
            result = []
        else:
            errors.append(path)
        route.fulfill(json=dict(code=0, data=result))

    page.route('**/*', respond)
    page.goto(SITE + '/accounts')
    if scenario == 'platform':
        expect(page.locator('.el-message')).to_contain_text('千川授权已失效')
        assert page.url == SITE + '/accounts'
        assert page.evaluate("localStorage.getItem('lynx.token')") == 'fixture'
    elif scenario == 'manual':
        page.locator('.user-menu-trigger').click()
        page.locator('.um__out').click()
        page.wait_for_url(SITE + '/login')
        page.locator('#code-phone').wait_for()
        assert not page.evaluate("localStorage.getItem('lynx.token')")
        assert page.evaluate('JSON.parse(sessionStorage.messages)') == []
    else:
        page.wait_for_url(SITE + '/login')
        expect(page.locator('.el-message')).to_have_text(MESSAGE)
        assert page.evaluate('JSON.parse(sessionStorage.messages)') == [MESSAGE]
        assert not page.evaluate("localStorage.getItem('lynx.token')")
        if scenario == 'parallel':
            assert len(pending) == 2
            assert not any(path.endswith('/current/accounts') for path, _ in calls)
        before = calls.copy()
        if scenario == 'initial':
            page.reload()
        page.locator('#code-phone').wait_for()
        assert page.evaluate('JSON.parse(sessionStorage.messages)') == [MESSAGE]
        assert calls == before
        page.fill('#code-phone', '13800000000')
        page.fill('#code-sms', '123456')
        page.check('#code-agree')
        page.click('button[type=submit]')
        page.wait_for_url(SITE + '/welcome')
        assert calls[-1][1] == 'Bearer fresh'
        assert page.evaluate("localStorage.getItem('lynx.token')") == 'fresh'
        assert page.evaluate('JSON.parse(sessionStorage.messages)') == [MESSAGE]
    assert sum(path.endswith('/logout') for path, _ in calls) == (1 if scenario == 'manual' else 0)
    assert not errors, errors
    page.close()
    print(scenario, 'OK')


with sync_playwright() as p:
    assert (DIST / 'index.html').is_file()
    chrome = p.chromium.launch(headless=True, executable_path=os.getenv('BROWSER_EXECUTABLE'))
    for case in ('initial', 'parallel', 'quiet', 'platform', 'manual'):
        check(chrome, case)
    chrome.close()
