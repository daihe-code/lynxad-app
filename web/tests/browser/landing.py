"""Offline landing page checks. Run after npm run build: python tests/browser/landing.py [screenshots-dir]."""
import os
import sys
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else None
DESKTOP = [
    # width, height, content width, bottom of hero
    (1920, 1080, 1440, 892),
    (1440, 900, 1248, 788),
    (1366, 768, 1204, 709),
    (1280, 720, 1152, 669),
]


def offline(route):
    url = urlparse(route.request.url)
    if url.hostname != "local.test" or route.request.method != "GET":
        return route.abort()
    if "/api/" in url.path:
        me = dict(userId="owner", nickname="张三", tenantId="sample", memberRole="OWNER")
        return route.fulfill(json=dict(code=0, data=me if url.path.endswith("/me") else {}))
    asset = (DIST / url.path.lstrip("/")).resolve()
    if not asset.is_relative_to(DIST):
        return route.abort()
    return route.fulfill(path=asset if asset.is_file() else DIST / "index.html")


def home(browser, logged_in):
    page = browser.new_page(reduced_motion="reduce")
    page.route("**/*", offline)
    if logged_in:
        page.add_init_script("localStorage.setItem('lynx.token', 'fixture')")
    page.goto("https://local.test/")
    expect(page.locator(".hero-start")).to_contain_text("进入工作台" if logged_in else "开始使用")
    expect(page.locator(".hero-examples img")).to_have_count(4)
    expect(page.locator(".reason-grid h3")).to_have_text(["你的AI广告投放团队", "创意素材“不限量”", "安全合规"])
    page.wait_for_function("""() => [...document.querySelectorAll('.hero-examples img')]
                            .every(img => img.naturalWidth > 0)""")
    return page


def check_layout(page, width, height, content_width=None, hero_bottom=None):
    page.set_viewport_size({"width": width, "height": height})
    page.wait_for_function("([w,h]) => innerWidth === w && innerHeight === h", arg=[width, height])
    page.evaluate("() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))")
    layout = page.evaluate("""() => {
        const rect = selector => document.querySelector(selector).getBoundingClientRect()
        return {
            overflow: document.documentElement.scrollWidth - innerWidth,
            widths: [...document.querySelectorAll('header > div, main .container-page, footer > div')]
                .map(el => Math.round(el.getBoundingClientRect().width)),
            heights: [...document.querySelectorAll('header,main > section,footer')].map(el => Math.round(el.offsetHeight)),
            hero: Math.round(rect('.bg-hero').bottom),
            captionGap: rect('.hero-monitor').top - rect('.hero-examples figure:nth-child(3) figcaption').bottom,
            titleLines: Math.round(rect('.hero-title').height /
                parseFloat(getComputedStyle(document.querySelector('.hero-title')).lineHeight)),
            columns: ['.challenge-grid','.feature-grid','.audience-grid','.reason-grid']
                .map(s => getComputedStyle(document.querySelector(s)).gridTemplateColumns.split(' ').length)
        }
    }""")
    print(width, layout)
    if OUT:
        page.screenshot(path=OUT / f"home-{width}.png", full_page=True, animations="disabled")
    assert layout["overflow"] == 0, layout
    assert layout["captionGap"] >= 2, layout
    assert layout["titleLines"] == 2, layout
    assert layout["columns"][-1] == (3 if width >= 1024 else 1), layout
    if content_width:
        assert all(abs(w - content_width) <= 1 for w in layout["widths"]), layout
        assert abs(layout["hero"] - hero_bottom) <= 2, layout
        assert layout["columns"][:3] == [4, 3, 3], layout


with sync_playwright() as pw:
    browser = pw.chromium.launch(headless=True, executable_path=os.getenv("BROWSER_EXECUTABLE"))
    page = home(browser, True)
    for size in DESKTOP:
        check_layout(page, *size)
    expect(page.locator(".hero-plans")).to_have_attribute("href", "/subscription")
    expect(page.locator(".home-workspace")).to_be_visible()
    expect(page.locator('footer a[href="https://tsm.miit.gov.cn/"]')).to_be_visible()
    for size in [(1536, 720), (1024, 768), (768, 1024), (390, 844), (320, 640)]:
        check_layout(page, *size)
    page.locator(".home-nav-toggle").click()
    expect(page.locator("#mobile-nav")).to_be_visible()
    page.keyboard.press("Escape")
    expect(page.locator("#mobile-nav")).to_be_hidden()
    page.locator(".faq-item summary").first.click()
    expect(page.locator(".faq-item > div").first).to_be_hidden()
    page.locator(".cta-actions .btn--glass").click()
    expect(page.get_by_role("dialog")).to_be_visible()
    page.keyboard.press("Escape")
    expect(page.get_by_role("dialog")).to_be_hidden()
    page.close()

    page = home(browser, False)
    expect(page.locator(".hero-plans")).to_have_attribute("href", "/login?redirect=/subscription")
    expect(page.locator(".hero-start")).to_have_attribute("href", "/login")
    browser.close()
