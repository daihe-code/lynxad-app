"""From web, after build: py tests/browser/material_replacement.py. No live HTTP."""
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
PLAN = "/api/v1/delivery/creation/draft"
account = dict(accountId="shop", platform="QIANCHUAN", accountName="示例店铺", status="ACTIVE",
               authorizedByUserId="owner", awemes=[dict(awemeId="101", name="示例", authTypes=[])])
product = dict(qcProductId="123", productId="123", name="洗发水")
calls = []


def video(mid, seconds):
    return dict(id=mid, engineMaterialId=mid, type="VIDEO", status="READY", productId="123",
                title="同名洗发水视频", titles=["洗发水"], durationSec=seconds, width=720, height=1280,
                previewUrl=f"/clip/{mid}.mp4", posterUrl=f"/clip/{mid}.svg")


def fixture(slot):
    items = [video("added", 22)]
    items.insert(slot, video("original", 20))
    return dict(planId="draft", name="示例计划", revision=5, step=3, reachedStep=3, publishStatus="NONE",
                accountId="shop", awemeId="101", products=[product], basicAnalysis=dict(canContinue=True),
                budget=300, smartBidType="SMART_BID_CUSTOM", roi2Goal=5, scheduleType="LONG",
                generationStatus="SUCCEEDED", generationProductIds=["123"], generationSelection=["123"], generationCounts=[],
                generationPendingProductIds=[], generationIssues=[], generationAdditions=[], materials=items, materialVersions=[
                    dict(sourceId="original", material=video("new", 25), decision="PENDING")])


def serve(route):
    url = urlparse(route.request.url)
    path = url.path
    if url.hostname != "local.test":
        return route.abort()
    if path.startswith("/clip/"):
        if path.endswith(".mp4"):
            return route.fulfill(status=204)
        return route.fulfill(content_type="image/svg+xml", body='<svg xmlns="http://www.w3.org/2000/svg"/>')
    if "/api/" not in path:
        file = (DIST / path.lstrip("/")).resolve()
        if not file.is_relative_to(DIST):
            return route.abort()
        return route.fulfill(path=file if file.is_file() else DIST / "index.html")
    path = path[path.index("/api/"):]
    data = []
    if path.endswith("/me"):
        data = dict(userId="owner", tenantId="tenant", memberRole="OWNER", nickname="示例",
                    subscriptionStatus="ACTIVE", periodStart="2020-01-01", periodEnd="2099-01-01")
    elif path.endswith("/welcome"):
        data = dict(acknowledged=True)
    elif path.endswith("/oauth/accounts"):
        data = [account]
    elif path.endswith("/generation-access"):
        data = dict(enabled=True, availablePoints=10000)
    elif path == PLAN:
        data = draft
    elif path.startswith(PLAN + "/materials/"):
        calls.append((path, route.request.post_data_json))
        if path != PLAN + "/materials/new/version-decision" or len(calls) > 1:
            return route.abort()
        draft["materials"][slot] = draft["materialVersions"].pop()["material"]
        draft["revision"] += 1
        data = draft
    route.fulfill(json=dict(code=0, data=data))


with sync_playwright() as engine:
    browser = engine.chromium.launch()
    for slot in (0, 1):
        draft = fixture(slot)
        calls.clear()
        page = browser.new_page(viewport=dict(width=1920, height=1080), service_workers="block")
        page.context.route("**/*", serve)
        page.add_init_script("localStorage.setItem('lynx.token','fixture')")
        errors = []
        page.on("pageerror", lambda err: errors.append(str(err)))
        page.on("console", lambda msg: errors.append(msg.text) if msg.type == "error" else None)
        page.goto("https://local.test/campaigns/create?draftId=draft")
        rows = page.locator(".matrow")
        expect(rows).to_have_count(2)
        rows.nth(1 - slot).locator(".material-select").click()
        button = rows.nth(slot).get_by_role("button", name="重新生成素材")
        expect(button).to_be_enabled()
        button.click()
        expect(page.locator(".version-card").first).to_contain_text("20")
        expect(page.locator(".version-card").last).to_contain_text("25")
        page.get_by_role("button", name="确认替换").click()
        expect(rows.nth(slot).locator(".material-select")).to_have_attribute("aria-pressed", "true")
        preview = page.locator('video[aria-label="投放视频"]')
        expect(preview).to_have_attribute("src", "/clip/new.mp4")
        expect(preview).to_have_attribute("poster", "/clip/new.svg")
        page.reload()
        expect(rows).to_have_count(2)
        expect(rows.nth(slot)).to_contain_text("25")
        expect(rows.nth(1 - slot)).to_contain_text("22")
        assert calls == [(PLAN + "/materials/new/version-decision",
                          dict(revision=5, decision="REPLACE", sourceId="original"))], calls
        assert not errors, errors
        page.close()
    browser.close()
