"""Offline login carousel regression. Run against a built web/dist with Playwright."""
import os
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright

DIST = Path("dist").resolve()


def offline(route):
    url = urlparse(route.request.url)
    asset = (DIST / url.path.lstrip("/")).resolve()
    if url.hostname != "local.test" or not asset.is_relative_to(DIST) or "/api/" in url.path:
        return route.abort()
    route.fulfill(path=asset if asset.is_file() else DIST / "index.html")


def check(browser, width):
    page = browser.new_page(viewport={"width": width, "height": 844}, reduced_motion="no-preference")
    page.route("**/*", offline)
    page.clock.install(time="2026-01-01T00:00:00Z")
    page.clock.pause_at("2026-01-01T00:00:01Z")
    page.goto("https://local.test/login")
    dots = page.locator(".login-dot")
    dots.first.wait_for()

    def advance(ms, index):
        page.clock.run_for(ms)
        active = dots.evaluate_all("dots => dots.map(dot => dot.getAttribute('aria-current') === 'true')")
        assert active == [i == index for i in range(4)], (width, ms, index, active)
        title = page.locator('.login-hero__slide:not([aria-hidden]) h1')
        assert title.text_content() == dots.nth(index).get_attribute("aria-label")

    advance(3000, 1)
    advance(1800, 1)
    dots.nth(3).click()
    advance(2999, 3)
    advance(1, 0)
    page.locator("#code-phone").fill("138")
    advance(3000, 1)
    assert page.locator("#code-phone").input_value() == "138"
    assert page.locator("#code-phone").evaluate("el => el === document.activeElement")
    page.locator("button[type=submit]").click()  # Local validation only.
    advance(3000, 2)

    # Background tabs and cached pages must neither advance nor accumulate timers.
    page.evaluate("""() => {
        Object.defineProperty(document, 'hidden', {value: true, configurable: true})
        document.dispatchEvent(new Event('visibilitychange'))
    }""")
    advance(9000, 2)
    page.evaluate("""() => {
        delete document.hidden
        document.dispatchEvent(new Event('visibilitychange'))
        window.dispatchEvent(new Event('pageshow'))
    }""")
    advance(3000, 3)
    page.evaluate("window.dispatchEvent(new Event('pagehide'))")
    advance(6000, 3)
    page.evaluate("window.dispatchEvent(new Event('pageshow'))")
    advance(3000, 0)

    def change_motion(setting):
        # The browser dispatches media changes on a rendering tick, outside the test clock.
        page.evaluate("""() => {
            const media = matchMedia('(prefers-reduced-motion: reduce)')
            window.motionChanged = new Promise(resolve =>
                media.addEventListener('change', () => resolve(media.matches), {once:true}))
        }""")
        page.emulate_media(reduced_motion=setting)
        assert page.evaluate("window.motionChanged") == (setting == "reduce")

    change_motion("reduce")
    dots.nth(1).click()
    advance(9000, 1)
    change_motion("no-preference")
    advance(3000, 2)

    page.locator(".login-brand").click()
    page.locator(".hero-start").wait_for()
    images = page.locator(".hero-examples img")
    assert images.count() == 4
    images.evaluate_all("images => Promise.all(images.map(img => img.decode()))")
    page.locator(".hero-start").click()
    dots.first.wait_for()
    advance(3000, 1)
    page.close()


with sync_playwright() as pw:
    chrome = pw.chromium.launch(executable_path=os.getenv("BROWSER_EXECUTABLE"), headless=True)
    for size in (1440, 390):
        check(chrome, size)
        print(size, "OK")
    chrome.close()
