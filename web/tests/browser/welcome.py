"""Offline new-user tour checks. Build web first, then run py tests/browser/welcome.py [screenshots-dir]."""
import os
import sys
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else None
SITE = "https://local.test"
EXAMPLES = [
    ("查看生成效果", "碎花连衣裙 · 素材示意", "商品原图", 3),
    ("查看复刻示例", "蜜桃气泡水 · 复刻示意", "目标商品", 3),
    ("查看盯盘过程", "消耗保护 · 模拟场景", "480 元", 0),
    ("查看开通指引", "开通指引", "请先在巨量千川完成开户", 0),
]


def check(browser, width, height, action, target, destination, retry=False):
    page = browser.new_page(viewport=dict(width=width, height=height), service_workers="block")
    page.set_default_timeout(6000)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    errors, writes = [], []
    page.on("pageerror", lambda exc: errors.append(str(exc)))

    def offline(route):
        req = route.request
        url = urlparse(req.url)
        path = url.path
        if url.hostname != "local.test":
            errors.append(url.hostname)
            return route.abort()
        if "/api/" not in path:
            asset = (DIST / path.lstrip("/")).resolve()
            assert asset.is_relative_to(DIST)
            return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")
        if req.method != "GET":
            writes.append((req.method, path[path.index("/api/"):]))
            if retry and len(writes) == 1:
                return route.fulfill(json=dict(code=409, message="保存失败"))
        data = []
        if path.endswith("/me"):
            data = dict(userId="owner", tenantId="new", memberRole="OWNER", subscriptionStatus="NONE",
                        qianchuanAccess=dict(status="ELIGIBLE"))
        elif path.endswith("/welcome"):
            data = dict(acknowledged=req.method == "PUT")
        elif path.endswith("/subscription"):
            data = dict(hasPaidSubscription=False, status="NONE")
        elif path.endswith("/contracts"):
            data = dict(trialEligible=True, current=None)
        elif path.endswith("/orders/pending"):
            data = None
        elif path.endswith("/workspaces/current"):
            data = dict(name="个人服务", accountLimit=1, accountsUsed=0)
        return route.fulfill(json=dict(code=0, data=data))

    page.route("**/*", offline)
    page.goto(SITE + "/onboarding")
    page.wait_for_url(SITE + "/welcome")
    expect(page.locator("h1")).to_contain_text("AI 广告投放团队")
    expect(page.locator(".examples article")).to_have_count(3)
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.wait_for_function("""async () => {
      const src = getComputedStyle(document.querySelector('.photo')).backgroundImage;
      const img = new Image();
      img.src = src.slice(5, -2);
      await img.decode();
      return img.naturalWidth > 0;
    }""")
    if OUT:
        page.screenshot(path=OUT / f"welcome-{width}.png", full_page=True)

    dialog = page.get_by_role("dialog")
    for index, (button, title, content, count) in enumerate(EXAMPLES):
        trigger = page.get_by_role("button", name=button)
        trigger.click()
        expect(dialog).to_have_accessible_name(title)
        expect(dialog).to_contain_text(content)
        expect(dialog.get_by_role("img")).to_have_count(count)
        assert dialog.evaluate("d => d.scrollWidth <= d.clientWidth && d.scrollHeight <= d.clientHeight")
        if OUT:
            page.screenshot(path=OUT / f"dialog-{width}-{index}.png")
        if index == 1:
            page.keyboard.press("Escape")
        elif index == 2:
            page.mouse.click(5, 5)
        else:
            dialog.get_by_role("button", name="返回").click()
        expect(dialog).to_be_hidden()
        expect(trigger).to_be_focused()
    assert not writes
    go = page.get_by_role("button", name=action)
    if retry:
        go.click()
        expect(page.locator(".el-message")).to_have_text("保存失败")
        expect(go).to_be_enabled()
        assert page.url == SITE + "/welcome"
    go.click()
    page.wait_for_url(SITE + target)
    expect(page.locator(destination).first).to_be_visible()
    assert writes == [("PUT", "/api/v1/tenant/users/me/welcome")] * (2 if retry else 1), writes
    assert not errors, errors
    page.close()
    print(width, target, "OK")


with sync_playwright() as pw:
    browser = pw.chromium.launch(headless=True, executable_path=os.getenv("BROWSER_EXECUTABLE"))
    check(browser, 1280, 800, "去授权账户", "/authorization", '[data-action="authorize-qianchuan"]')
    check(browser, 820, 768, "暂时跳过，进入工作台", "/campaigns", ".campaign-shell")
    check(browser, 390, 844, "查看服务套餐", "/subscription", ".subscription-reference-shell", retry=True)
    check(browser, 320, 568, "暂时跳过，进入工作台", "/campaigns", ".campaign-shell")
    browser.close()
