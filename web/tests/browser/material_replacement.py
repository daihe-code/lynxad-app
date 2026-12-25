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
    clock = {"original": "08:20:00", "added": "08:21:30", "new": "09:00:01",
             "card": "10:23:45", "carousel": "11:14:10"}.get(mid, "12:01:02")
    return dict(id=mid, engineMaterialId=mid, type="VIDEO", status="READY", productId="123",
                generatedAt=f"2026-12-25T{clock}Z",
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
        expect(rows.nth(slot).locator(".matrow__meta")).to_contain_text("生成时间：2026-12-25 16:20:00")
        expect(rows.nth(1 - slot).locator(".material-time")).to_have_text("生成时间：2026-12-25 16:21:30")
        rows.nth(1 - slot).locator(".material-select").click()
        meta = rows.nth(slot).locator(".matrow__meta")
        assert meta.evaluate("""el => {
            const [spec, stamp] = Array.from(el.children, node => node.getBoundingClientRect());
            return stamp.left > spec.right && Math.abs(stamp.top - spec.top) < 2 && stamp.right <= el.getBoundingClientRect().right + 1;
        }"""), "Desktop timestamp belongs alongside the video metadata"
        button = rows.nth(slot).get_by_role("button", name="重新生成素材")
        expect(button).to_be_enabled()
        button.click()
        expect(page.locator(".version-card").first).to_contain_text("20")
        expect(page.locator(".version-card").last).to_contain_text("25")
        page.get_by_role("button", name="确认替换").click()
        expect(rows.nth(slot).locator(".material-time")).to_have_text("生成时间：2026-12-25 17:00:01")
        expect(rows.nth(slot).locator(".material-select")).to_have_attribute("aria-pressed", "true")
        preview = page.locator('video[aria-label="投放视频"]')
        expect(preview).to_have_attribute("src", "/clip/new.mp4")
        expect(preview).to_have_attribute("poster", "/clip/new.svg")
        page.reload()
        expect(rows).to_have_count(2)
        expect(rows.nth(slot)).to_contain_text("25")
        expect(rows.nth(slot).locator(".material-time")).to_have_text("生成时间：2026-12-25 17:00:01")
        expect(rows.nth(1 - slot).locator(".material-time")).to_have_text("生成时间：2026-12-25 16:21:30")
        expect(rows.nth(1 - slot)).to_contain_text("22")
        assert calls == [(PLAN + "/materials/new/version-decision",
                          dict(revision=5, decision="REPLACE", sourceId="original"))], calls
        page.set_viewport_size(dict(width=390, height=844))
        assert meta.evaluate("el => el.scrollWidth <= el.clientWidth + 1"), "Mobile timestamp must wrap without overflow"
        assert not errors, errors
        page.close()
    # A previously saved draft can have READY rows and a pending component in another tab.
    # A fresh inspection must unlock publishing even when the draft revision is unchanged.
    draft = fixture(0)
    progress = dict(stage="REGISTRATION", generationStatus="SUCCEEDED", storageStatus="PENDING",
                    reviewStatus="SUCCEEDED", syncStatus="SUCCEEDED",
                    components=[dict(component="IMAGE_5", storageStatus="PENDING")])
    draft.update(materialVersions=[], materials=[
        video("original", 26), video("added", 21),
        dict(video("card", 0), type="IMAGE", imageUrls=["/clip/card.svg"]),
        dict(video("carousel", 0), type="CAROUSEL", previewUrl=None, posterUrl="/clip/0.svg?Signature=a",
             imageUrls=[f"/clip/{i}.svg?Signature=a" for i in range(6)],
             processing=progress)])
    draft["generationAdditions"] = [
        dict(id=f"job-{mid}", materialId=mid, productId="123", type="VIDEO", status="SUCCEEDED")
        for mid in ("original", "added")]
    page = browser.new_page(viewport=dict(width=1366, height=768), service_workers="block")
    page.context.route("**/*", serve)
    page.add_init_script("localStorage.setItem('lynx.token','fixture')")
    writes, errors = [], []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.on("request", lambda req: writes.append(req.url) if PLAN in req.url and req.method != "GET" else None)
    page.goto("https://local.test/campaigns/create?draftId=draft")
    publish = page.get_by_role("button", name="发布投放", exact=True)
    badges = page.locator(".matrow__tag").get_by_text("生成完成", exact=True)
    expect(badges).to_have_count(2)
    expect(publish).to_be_disabled()
    expect(page.locator(".creation-footer__hint")).to_contain_text("图文：正在保存图片 6")
    page.get_by_role("button", name="定位素材").click()
    expect(page.get_by_role("tab", name="图文")).to_have_attribute("aria-selected", "true")
    expect(page.locator(".material-select")).to_be_focused()
    expect(page.locator(".material-time")).to_have_count(0)
    expect(badges).to_have_count(0)
    page.get_by_role("button", name="查看第 6 张图片").click()
    frame = page.locator(".feed-visual img")
    expect(frame).to_have_attribute("src", "/clip/5.svg?Signature=a")
    frame.evaluate("img => window.lastFrame = img")
    carousel = draft["materials"][-1]
    carousel.update(posterUrl="/clip/0.svg?Signature=b",
                    imageUrls=[f"/clip/{i}.svg?Signature=b" for i in range(6)])
    progress.update(stage="READY", storageStatus="SUCCEEDED", components=[
        dict(component=key, storageStatus="SUCCEEDED", reviewStatus="NOT_REQUIRED", syncStatus="SUCCEEDED")
        for key in ["TEXT"] + [f"IMAGE_{i}" for i in range(6)]])
    expect(publish).to_be_enabled(timeout=10000)
    expect(page.locator(".material-time")).to_have_text("生成时间：2026-12-25 19:14:10")
    expect(badges).to_have_count(1)
    expect(page.locator(".creation-footer__hint")).to_have_count(0)
    expect(page.locator(".feed-format")).to_have_text("6 / 6")
    assert frame.evaluate("img => img === window.lastFrame && img.getAttribute('src') === '/clip/5.svg?Signature=a'"), \
        "Signing the same image again must not replace or reload the displayed frame"
    # An expired URL can fail after the refresh; recover with the new signature.
    frame.dispatch_event("error")
    expect(frame).to_have_attribute("src", "/clip/5.svg?Signature=b")
    expect(page.locator(".preview-error")).to_have_count(0)
    page.get_by_role("button", name="上一张图片").click()
    expect(frame).to_have_attribute("src", "/clip/4.svg?Signature=b")
    page.get_by_role("button", name="下一张图片").click()
    carousel["imageUrls"][5] = "/clip/replaced.svg?Signature=c"
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(frame).to_have_attribute("src", "/clip/replaced.svg?Signature=c")
    page.get_by_role("tab", name="头条", exact=True).click()
    page.get_by_role("button", name="下一张图片").click()
    other = page.locator(".placement-media img")
    expect(other).to_have_attribute("src", "/clip/1.svg?Signature=b")
    other.evaluate("img => window.lastFrame = img")
    carousel["imageUrls"] = [f"/clip/{i}.svg?Signature=d" for i in range(7)]
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(page.locator(".placement-gallery span")).to_have_text("2/7")
    assert other.evaluate("img => img === window.lastFrame && img.getAttribute('src') === '/clip/1.svg?Signature=b'")
    carousel["imageUrls"][1] = "/clip/1.svg?version=2&Signature=e"
    page.evaluate("window.dispatchEvent(new Event('focus'))")
    expect(other).to_have_attribute("src", "/clip/1.svg?version=2&Signature=e")
    page.reload()
    expect(publish).to_be_enabled()
    for tab, count in (("视频", 2), ("图片", 1), ("图文", 1)):
        page.get_by_role("tab", name=tab).click()
        expect(badges).to_have_count(count)
        expect(page.locator(".material-time")).to_have_count(count)
        if tab == "图片":
            expect(page.locator(".material-time")).to_have_text("生成时间：2026-12-25 18:23:45")
    # Source and completion belong to each material, even without addition history.
    draft.update(generationAdditions=[], materials=[
        dict(video("library", 22), engineMaterialId=None, source="LYNX", addedVia="LIBRARY",
             generatedAt=None, assetCreatedAt="2026-12-20T05:05:00Z"),
        dict(video("upload", 18), engineMaterialId=None, source="UPLOAD", assetCreatedAt="2026-12-21T06:00:05Z"),
        dict(video("failed", 23), status="FAILED"),
        dict(video("pending", 24), status="PROCESSING"),
        dict(video("product", 0), type="IMAGE", deliverySource="product_reference", imageUrls=["/clip/product.svg"])])
    page.reload()
    expect(page.locator(".matrow")).to_have_count(4)
    expect(page.locator(".material-time")).to_have_text(["入库时间：2026-12-20 13:05:00", "上传时间：2026-12-21 14:00:05"])
    expect(badges).to_have_count(1)
    expect(page.locator(".matrow__tag").filter(has_text="来源素材库")).to_contain_text("生成完成")
    page.get_by_role("tab", name="图片").click()
    expect(page.locator(".matrow__tag")).to_contain_text("商品原图版")
    expect(page.locator(".material-time")).to_have_count(0)
    expect(badges).to_have_count(0)
    assert not writes and not errors, (writes, errors)
    page.close()
    browser.close()
