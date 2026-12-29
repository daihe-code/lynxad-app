"""Offline browser regression for the remake wizard. Run in web/ after npm run build."""
import os
import re
import sys
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import expect, sync_playwright

DIST = Path("dist").resolve()
FAILED_TASK_ID = "12345678-1234-4abc-8def-123456789abc"
OUT = Path(sys.argv[1])
OUT.mkdir(parents=True, exist_ok=True)
assert (DIST / "index.html").is_file()


def fixture(path, request, submissions, fallback_supported, empty_photo):
    if path.endswith("/me"):
        return dict(tenantId="sample", userId="owner", nickname="示例用户", tenantName="个人服务",
                    memberRole="OWNER", displayPlanName="专业版",
                    subscriptionPlanCode="P2", subscriptionStatus="ACTIVE",
                    periodStart="2020-01-01", periodEnd="2099-01-01")
    if path.endswith("/welcome"):
        return dict(acknowledged=True)
    if path.endswith(("/workspaces", "/current")):
        space = dict(tenantId="sample", name="个人服务", role="OWNER", isTeam=False,
                     accountLimit=10, accountsUsed=1, wallet=dict(availablePoints=15000))
        return [space] if path.endswith("/workspaces") else space
    if path.endswith("/oauth/accounts"):
        return [dict(accountId="other", accountName="另一店铺", platform="QIANCHUAN",
                     status="ACTIVE", credentialSource="OAUTH",
                     awemes=[dict(awemeId="other-shop", name="另一账号", isPrimary=True)]),
                dict(accountId="binding", accountName="示例店铺", platform="QIANCHUAN",
                     status="ACTIVE", credentialSource="OAUTH",
                     awemes=[dict(awemeId="primary", name="主号", isPrimary=True),
                             dict(awemeId="shop", name="已选抖音号", isPrimary=False)])]
    if path.endswith("/creative/library"):
        return dict(items=[], tabCounts=dict(video=0, image=0, carousel=0),
                    statusCounts=dict(all=0, used=0, unused=0, reviewing=0, rejected=0), pageInfo=dict(page=1, total=0), qianchuanBound=True)
    if path.endswith("/products"):
        params = parse_qs(urlparse(request.url).query)
        assert params["accountId"] == ["binding"] and params["awemeId"] == ["shop"], params
        return dict(items=[dict(name="示例运动上衣", qcProductId="123",
                                imageUrl="https://local.test/product.svg",
                                imageUrls=["https://local.test/product.svg?card=2"])], total=1)
    if path.endswith("/video-remakes/capability"):
        return dict(modelProfile="happywan_remake_v1", ready=True, subscribed=True,
                    productPeopleSupported=True, sourcePeopleSupported=True, sourceMatchingAvailable=True,
                    cardModelSupported=True, cardFallbackSupported=fallback_supported, alternateCardSupported=True,
                    platformOverlaySupported=fallback_supported,
                    availablePoints=15000)
    if path.endswith("/video-remakes/estimate"):
        params = parse_qs(urlparse(request.url).query)
        assert set(params) == {"seconds", "resolution", "mode", "audio"}
        return dict(points=762 if params["mode"] == ["idea"] else 1731)
    if path.endswith("/uploads/link"):
        assert parse_qs(urlparse(request.url).query)["bindingId"] == ["binding"]
        return dict(assetId="issued", durationSeconds=17, width=720, height=1280, status="ready")
    if path.endswith("/video-remakes") and request.method == "POST":
        assert request.post_data_json["bindingId"] == "binding" and request.post_data_json["awemeId"] == "shop"
        submissions.append(request.post_data_json)
        return dict(id="task", phase="PLANNING")
    history = [
        dict(id=FAILED_TASK_ID, phase="FAILED", product="示例运动上衣", stage="source_model_product_image"),
        dict(id="pending", phase="GENERATING", product="回执示例", stage="receipt_pending"),
        dict(id="restoring", phase="GENERATING", product="分段示例", stage="recovering_2_of_3"),
    ]
    for row in history:
        row["createdAt"] = "2026-12-20T12:00:00Z"
        if path.endswith("/video-remakes/" + row["id"]):
            return row
    if path.endswith("/video-remakes"):
        return history
    if path.endswith("/video-remakes/task"):
        settings = submissions[0]["remake"]
        audio = settings["audio"]
        delivered = "新同期声" if audio == "native" else "新音色配音"
        generated = empty_photo and submissions[0].get("gallery", {}).get("allowGeneratedActor") is True
        if empty_photo and not generated:
            return dict(id="task", phase="FAILED", stage="source_card_model",
                        sourceIssue=dict(subject="gallery", image=2, reason="fixed_logo"),
                        product="示例运动上衣", createdAt="2026-12-20T12:00:00Z")
        return dict(id="task", phase="SUCCEEDED", product="示例运动上衣", createdAt="2026-12-20T12:00:00Z",
                    requestedSound={k: settings[k] for k in ("audio", "reuseMusic", "reuseSinging", "reuseVoice")},
                    plan=dict(sound_summary=delivered + " · 曲库配乐",
                              platform_overlay=(dict(method="local", trimmed_seconds=3.08)
                                                if submissions[0]["remake"].get("processPlatformOverlay") else None),
                              generated_actor=generated, image_reshoot=generated,
                              scene_change="full" if generated else None,
                              restage_reason="effects" if generated else None,
                              card_model=submissions[0].get("productPeopleMode") == "card" and not generated))
    return []


def check_preview(page, width, expired):
    preview = page.locator(".remake-preview-dialog")
    example = page.locator(".remake-preview-detail")
    detail = page.locator(".asset-subscription-dialog")
    if expired:
        page.goto("https://local.test/creatives?remakeTask=" + FAILED_TASK_ID)
    else:
        page.goto("https://local.test/creatives")
        page.get_by_role("button", name="爆款复刻").click()
    expect(preview).to_be_visible()
    expect(preview.locator("input, .remake-submit")).to_have_count(0)
    expect(page.locator(".el-message-box, .remake-dialog")).to_have_count(0)
    expect(preview.get_by_role("button", name="下一步")).to_be_disabled()
    expect(preview.locator(".notice a")).to_have_attribute("href", "/subscription")
    expect(preview.locator(".photo")).to_have_count(3)
    page.screenshot(path=OUT / f"preview-{width}.png", animations="disabled")
    assert preview.bounding_box()["width"] <= min(880, width - 28)
    assert preview.locator(".el-dialog__body").evaluate("el => el.scrollWidth <= el.clientWidth")
    preview.get_by_role("button", name="查看复刻示例").click()
    expect(example).to_contain_text("蜜桃气泡水 · 复刻示意")
    expect(example).to_contain_text("借鉴参考创意的冰块与气泡构图，突出目标饮料的清爽口感。")
    expect(example.locator(".strip .photo")).to_have_text(["参考创意", "目标商品", "复刻示意"])
    assert example.bounding_box()["width"] <= min(412, width - 28)
    assert example.locator(".el-dialog__body").evaluate("el => el.scrollWidth <= el.clientWidth")
    page.screenshot(path=OUT / f"example-{width}.png", animations="disabled")
    example.get_by_role("button", name="返回复刻流程", exact=True).click()
    expect(example).not_to_be_visible()
    expect(preview).to_be_visible()
    preview.get_by_role("button", name="放大查看蜜桃气泡水复刻示例").click()
    expect(example).to_be_visible()
    page.keyboard.press("Escape")
    expect(example).not_to_be_visible()
    expect(preview.get_by_role("button", name="下一步")).to_be_disabled()
    for action in ("选用示例视频", "从素材库选择", "粘贴链接", "点击选择或拖入参考视频", "2 选择目标商品", "3 确认生成"):
        preview.get_by_role("button", name=action).click()
        expect(detail).to_contain_text("开通服务套餐，继续爆款复刻")
        expect(detail).to_contain_text("生成视频将消耗积分，提交前可查看预计用量")
        if action == "选用示例视频":
            page.screenshot(path=OUT / f"offer-{width}.png", animations="disabled")
            assert detail.locator(".el-dialog__body").evaluate("el => el.scrollWidth <= el.clientWidth")
        detail.get_by_role("button", name="暂不开通").click()
        expect(detail).not_to_be_visible()
        expect(preview.get_by_role("button", name="下一步")).to_be_disabled()
        if action == "选用示例视频":
            expect(preview).to_contain_text("仅演示")
            preview.get_by_role("button", name="重新选择").click()
    preview.locator(".drop-zone").dispatch_event("drop")
    expect(detail).to_be_visible()
    page.keyboard.press("Escape")
    expect(detail).not_to_be_visible()
    expect(preview).to_be_visible()
    preview.locator(".el-dialog__headerbtn").click()
    expect(preview).not_to_be_visible()
    expect(page).to_have_url("https://local.test/creatives")
    page.get_by_role("button", name="爆款复刻").click()
    if expired:
        preview.locator(".notice a").click()
    else:
        preview.get_by_role("button", name="本地上传").click()
        detail.get_by_role("link", name="查看服务套餐").click()
    page.wait_for_url("https://local.test/subscription")


def check(browser, width, height, preserve=False, card=False,
          fallback_supported=True, opt_out=False, empty_photo=False, preview=None):
    page = browser.new_page(viewport=dict(width=width, height=height), service_workers="block")
    page.set_default_timeout(5000)
    submissions, errors = [], []
    before_expiry = preview == "boundary"
    if before_expiry:
        page.clock.install(time=datetime(2026, 12, 29, 12, 0, tzinfo=timezone.utc))
    page.on("filechooser", lambda _: errors.append("Unexpected file chooser"))

    def route(r):
        parsed = urlparse(r.request.url)
        if parsed.hostname != "local.test":
            return r.abort()
        path = parsed.path
        if "/api/" in path:
            paid_setup = before_expiry and path.endswith(("/video-remakes/capability", "/products"))
            if preview and not paid_setup and ("/video-remakes" in path or "/uploads" in path or path.endswith("/products")):
                errors.append(path)
                return r.abort()
            data = fixture(path, r.request, submissions, fallback_supported, empty_photo)
            if preview == "boundary" and path.endswith("/me"):
                data.update(periodEnd="2026-12-29T12:00:30Z")
            elif preview and path.endswith("/me"):
                data.update(subscriptionStatus="NONE" if preview == "new" else "ACTIVE", periodEnd="2021-01-01")
            if preview == "new" and path.endswith("/oauth/accounts"):
                data = []
            if preview == "new" and path.endswith("/creative/library"):
                data["qianchuanBound"] = False
            if preview and path.endswith("/subscription"):
                data = dict(hasPaidSubscription=False, status="NONE")
            if preview and path.endswith("/contracts"):
                data = dict(trialEligible=True, current=None)
            return r.fulfill(json=dict(code=0, data=data))
        if path == "/product.svg":
            return r.fulfill(content_type="image/svg+xml", body='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48"><path fill="#9191dd" d="M16 4Q24 16 32 4L47 12 42 22 36 19V44H12V19L6 22 1 12Z"/></svg>')
        asset = (DIST / path.lstrip("/")).resolve()
        if not asset.is_relative_to(DIST):
            return r.abort()
        return r.fulfill(path=asset if asset.is_file() else DIST / "index.html")

    page.context.route("**/*", route)
    page.add_init_script("""{
        localStorage.setItem('lynx.token','fixture');
        const scope = JSON.stringify(['sample', 'owner']);
        localStorage.setItem('lynx.campaign.account:' + scope, 'binding');
        localStorage.setItem('lynx.creation.inputs.v1:account:' + encodeURIComponent(scope),
            JSON.stringify({accountId: 'binding', awemeId: 'shop', savedAt: Date.now()}));
    }""")
    page.on("pageerror", lambda error: errors.append(str(error)))
    try:
        if preview == "boundary":
            page.goto("https://local.test/creatives")
            with page.expect_response("**/products?*"):
                page.get_by_role("button", name="爆款复刻").click()
            expect(page.locator(".remake-dialog .remake-source-switch")).to_be_visible()
            before_expiry = False
            page.clock.fast_forward(32000)
            expect(page.locator(".remake-dialog")).to_have_count(0)
            expect(page.locator(".remake-preview-dialog").get_by_role("button", name="下一步")).to_be_disabled()
            page.get_by_role("button", name="从素材库选择").click()
            expect(page.locator(".asset-subscription-dialog")).to_contain_text("开通服务套餐，继续爆款复刻")
            page.get_by_role("button", name="暂不开通").click()
            expect(page.locator(".asset-subscription-dialog")).not_to_be_visible()
            page.locator(".remake-preview-dialog .el-dialog__headerbtn").click()
            expect(page.locator(".remake-preview-dialog")).not_to_be_visible()
            page.get_by_role("button", name="上传素材", exact=True).click()
            expect(page.locator(".asset-subscription-dialog")).to_contain_text("服务套餐已到期")
            expect(page.locator("input[type=file]")).to_have_count(0)
            assert not errors and not submissions, errors
            print("Verified expiry while open", flush=True)
            return
        if preview:
            check_preview(page, width, preview == "expired")
            assert not errors and not submissions, errors
            print("Verified preview", preview, width, flush=True)
            return
        page.goto("https://local.test/creatives")
        if width == 1440:
            picker = page.locator(".campaign-account-select")
            picker.click()
            page.get_by_role("option", name="全部广告账户").click()
            page.get_by_text("爆款复刻", exact=True).first.click()
            expect(page.locator(".remake-access")).to_contain_text("请先在页面顶部选择")
            expect(page.locator(".remake-submit")).to_have_count(0)
            page.get_by_role("button", name="返回素材中心").click()
            picker.click()
            page.get_by_role("option", name=re.compile("示例店铺")).click()
        page.get_by_text("爆款复刻", exact=True).first.click()
        page.get_by_text("粘贴链接", exact=True).click()
        link_panel = page.locator(".remake-link-import")
        link_input = link_panel.locator("input")
        expect(link_input).to_have_attribute("placeholder", "粘贴视频链接或整段分享文案")
        expect(link_panel).to_contain_text("自动提取链接")
        expect(link_panel).not_to_contain_text(re.compile(r"douyin|https?://", re.I))
        link_input.fill("https://v.douyin.com/example/")
        expect(link_panel).to_contain_text("链接格式正确")
        if width in (390, 1280) and card:
            page.screenshot(path=OUT / f"reference-link-{width}.png", animations="disabled")
            rows = [link_input, link_panel.locator(".remake-success"), link_panel.locator(".remake-muted"),
                    link_panel.get_by_role("button", name="获取并预览"), page.locator(".remake-rights-row label")]
            boxes = [row.bounding_box() for row in rows]
            for above, below in zip(boxes, boxes[1:]):
                assert below["y"] - above["y"] - above["height"] >= 10, boxes
            assert page.locator(".remake-main").evaluate("el => el.scrollWidth <= el.clientWidth")
        page.locator(".remake-rights-row input").check()
        advance = page.locator(".remake-submit")
        advance.click()
        page.locator(".remake-product").first.click()
        expect(page.locator(".remake-pick-product select")).to_have_count(0)
        if width == 1280:
            page.screenshot(path=OUT / "product-account.png", animations="disabled")
        advance.click()
        expect(page.get_by_role("radio", name="自动选角", exact=True)).to_be_checked()
        expect(page.locator(".remake-person-hint")).to_contain_text("优先从形象库匹配")
        if card:
            grant = page.locator(".remake-rights-row input")
            page.get_by_role("radio", name="保留原片模特").check()
            grant.check()
            option = "优先使用商品卡模特" if fallback_supported else "使用商品卡模特"
            page.get_by_role("radio", name=option, exact=True).check()
            expect(grant).not_to_be_checked()
            expect(advance).to_be_disabled()
            other = page.get_by_role("checkbox", name=re.compile("首选图不可用时"))
            expect(other).to_be_checked()
            expect(page.locator(".remake-rights-row")).to_contain_text("所有商品卡图中模特均为成年人")
            fallback = page.get_by_role("checkbox", name=re.compile("AI 模特"))
            if fallback_supported:
                expect(fallback).to_be_checked()
                expect(page.locator(".remake-person-hint")).to_contain_text("优先从形象库匹配")
            else:
                expect(fallback).to_have_count(0)
            page.get_by_role("radio", name="商品卡模特图 1").check()
            expect(advance).to_be_disabled()
            if opt_out:
                grant.check()
                fallback.uncheck()
                expect(grant).not_to_be_checked()
                expect(advance).to_be_disabled()
            grant.check()
            expect(advance).to_be_enabled()
            selected = page.get_by_role("radio", name="商品卡模特图 2")
            selected.check()
            if fallback_supported:
                expect(fallback).to_be_checked(checked=not opt_out)
            expect(grant).not_to_be_checked()
            grant.check()
            page.get_by_role("button", name="移除商品图 2").click()
            expect(advance).to_be_disabled()
            expect(grant).not_to_be_checked()
            page.get_by_text("恢复原图", exact=True).click()
            expect(selected).not_to_be_checked()
            selected.check()
            if fallback_supported:
                expect(fallback).to_be_checked(checked=not opt_out)
            grant.check()
            expect(other).to_be_checked()
            other.uncheck()
            expect(grant).not_to_be_checked()
            expect(advance).to_be_disabled()
            if not opt_out:
                other.check()
            grant.check()
            page.screenshot(path=OUT / f"card-{width}.png", animations="disabled")
        elif preserve:
            actor = page.locator('.remake-person-options input[value="source"]')
            grant = page.locator(".remake-rights-row input")
            grant.check()
            actor.check()
            expect(grant).not_to_be_checked()
            expect(advance).to_be_disabled()
            expect(page.locator(".remake-rights-row")).to_contain_text("原片出镜模特均为成年人")
            expect(page.get_by_text("上传指定人物图片")).to_have_count(0)
            grant.check()
            expect(advance).to_be_enabled()
            page.locator('.remake-person-options input[value="replace"]').check()
            expect(grant).not_to_be_checked()
            expect(advance).to_be_disabled()
            actor.check()
            expect(grant).not_to_be_checked()
            grant.check()
            page.screenshot(path=OUT / f"source-model-{width}.png", animations="disabled")
        else:
            page.locator('.remake-person-options input[value="none"]').check()
        advance.click()
        controls = page.locator(".remake-settings")
        expect(controls).to_be_visible()
        expect(controls.get_by_role("checkbox", name=re.compile("处理抖音角标"))).to_have_count(0)
        expect(controls).not_to_contain_text("优先匹配同源无水印视频")
        music, singing, voice = [controls.get_by_role("checkbox", name=re.compile("^" + label))
                                 for label in ("保留原配乐", "保留歌曲演唱", "沿用原片音色")]
        for option in [music, singing, voice]:
            expect(option).to_be_visible()
            expect(option).to_be_checked()
            expect(option).to_be_enabled()
        expect(controls).to_contain_text("优先保留原配乐及演唱 · 优先原片音色")
        expect(page.locator(".remake-summary")).to_contain_text("优先保留原配乐及演唱 · 优先原片音色")
        expect(page.locator(".remake-summary")).to_contain_text("预估 1,731 积分")
        page.screenshot(path=OUT / f"default-{width}.png", animations="disabled")
        mode, audio, orientation = [controls.locator("select").nth(i) for i in range(3)]
        mode_tip = controls.locator("#remake-mode-effect")
        audio_tip = controls.locator("#remake-audio-effect")
        if card:
            expect(mode).to_have_value("auto")
            expect(mode.locator('option[value="edit"]')).to_have_js_property("disabled", True)
            expect(mode.locator('option[value="montage"]')).to_have_js_property("disabled", True)
            expect(mode.locator('option[value="reference"]')).to_have_js_property("disabled", False)
            enabled = fallback_supported and not opt_out
            expect(mode_tip).to_contain_text("用完整选段作参考")
            expect(mode_tip).not_to_contain_text("确认")
            expect(page.locator(".remake-summary")).to_contain_text(
                "仅使用商品卡模特" if opt_out else "可换同款图")
            advance.click()
            if empty_photo and not enabled:
                expect(page.get_by_text("未发起视频生成，未扣积分", exact=False)).to_be_visible()
                expect(page.locator("body")).not_to_contain_text(re.compile("第 2 张|第三方标识|fixed_logo"))
                page.get_by_role("button", name="调整复刻设置").click()
                expect(selected).to_be_checked()
                expect(other).not_to_be_checked()
                expect(fallback).not_to_be_checked()
                expect(grant).not_to_be_checked()
                expect(advance).to_be_disabled()
            elif empty_photo:
                expect(page.get_by_text("已按设置使用 AI 模特", exact=False)).to_be_visible()
                expect(page.get_by_text("成片已就绪", exact=True)).to_be_visible()
                expect(page.locator(".remake-result-info")).not_to_contain_text(re.compile("重拍|未使用原片画面"))
                expect(page.get_by_role("button", name=re.compile("重拍|开始生成"))).to_have_count(0)
            else:
                expect(page.get_by_text("出镜设置：使用商品卡模特", exact=False)).to_be_visible()
            if enabled or not empty_photo:
                expect(page.locator(".remake-sound-result")).to_be_visible()
            assert len(submissions) == 1
            data = submissions[0]
            assert "processPlatformOverlay" not in data["remake"]
            if fallback_supported and not empty_photo:
                expect(page.get_by_text("已去除 3.08 秒独立片尾", exact=False)).to_have_count(0)
            assert data["productPeopleMode"] == "card" and data["portraitTermsConfirmed"]
            assert data["gallery"]["cardModelUrl"] == "https://local.test/product.svg?card=2"
            assert data["gallery"].get("allowGeneratedActor") == (True if enabled else None)
            assert data["gallery"].get("allowAlternateCard") == (None if opt_out else True)
            assert all(data["remake"][k] for k in ("reuseMusic", "reuseSinging", "reuseVoice"))
            assert not set(data).intersection({"preserveSourcePeople", "portraitImageId", "portraitId", "portraitName"})
            assert not errors, errors
            print("Verified card model", width)
            return
        if preserve:
            expect(mode).to_have_value("edit")
            expect(mode).to_be_disabled()
            expect(mode_tip).to_contain_text("保留原片模特")
            expect(orientation).to_have_value("source")
            expect(orientation).to_be_disabled()
            expect(controls.get_by_label("成片时长")).to_be_disabled()
            expect(audio).to_have_value("auto")
            expect(audio).to_be_disabled()
            page.screenshot(path=OUT / f"source-confirm-{width}.png", animations="disabled")
            advance.click()
            expect(page.locator(".remake-sound-result")).to_be_visible()
            assert len(submissions) == 1
            data = submissions[0]
            assert data["preserveSourcePeople"] and data["portraitTermsConfirmed"]
            assert not set(data).intersection({"productPeopleMode", "portraitImageId", "portraitId", "portraitName"})
            assert data["remake"] == dict(mode="edit", audio="auto", reuseMusic=True, reuseVoice=True,
                                          reuseSinging=True, start=0, orientation="source", preview=False, instruction="")
            page.get_by_text("返回任务列表", exact=True).click()
            rows = page.locator(".remake-history-list li")
            pending = rows.filter(has_text="回执示例")
            expect(pending).to_contain_text("回执待核对")
            pending.get_by_text("查看任务").click()
            expect(page.locator(".remake-progress-content")).to_contain_text("请勿重复创建")
            page.get_by_text("返回任务列表", exact=True).click()
            rows.filter(has_text="分段示例").get_by_text("查看任务").click()
            expect(page.locator(".remake-progress-content")).to_contain_text("正在找回第 2 段，共 3 段")
            expect(page.locator(".remake-progress-content")).to_contain_text("无需重新提交")
            page.get_by_text("返回任务列表", exact=True).click()
            rows.filter(has_text="示例运动上衣").get_by_text("查看任务").click()
            expect(page.get_by_text("请补充一张不含人脸的同款商品图", exact=False)).to_be_visible()
            header = page.locator(".remake-task-header")
            task_id = header.get_by_text(f"任务 ID {FAILED_TASK_ID}", exact=True).bounding_box()
            back = header.get_by_role("button", name="返回任务列表")
            assert task_id["x"] + task_id["width"] < back.bounding_box()["x"]
            assert header.evaluate("el => el.scrollWidth <= el.clientWidth")
            back.click()
            expect(rows).to_have_count(3)
            assert len(submissions) == 1
            assert not errors, errors
            print("Verified source model", width)
            return
        expect(mode_tip).to_contain_text("用完整选段作参考")
        expect(audio_tip).to_contain_text("旁白仍用旁白，对话仍用对话")
        for field, tip in ((mode, mode_tip), (audio, audio_tip)):
            expect(tip).to_be_visible()
            expect(field).to_have_attribute("aria-describedby", tip.get_attribute("id"))
            assert tip.bounding_box()["y"] >= field.bounding_box()["y"] + field.bounding_box()["height"] - 1

        for value, effect in (("edit", "尽量保留原场景"), ("reference", "不直接修改原画面"),
                              ("idea", "重新设计故事和镜头"), ("montage", "展示款式和细节")):
            mode.select_option(value)
            expect(mode_tip).to_contain_text(effect)
            if value == "idea":
                expect(audio_tip).to_contain_text("原片只有音乐时，不加人声讲解")
                expect(page.locator(".remake-summary")).to_contain_text("预估 762 积分")
                assert not submissions
            expect(audio).to_be_disabled()
            expect(audio).to_have_value("auto")
            expect(audio.locator("option")).to_have_count(1)

        mode.select_option("edit")
        adapt = page.get_by_role("checkbox", name=re.compile("无法直接换品时"))
        expect(adapt).to_have_count(0)
        mode.select_option("reference")
        mode.select_option("edit")
        expect(adapt).to_have_count(0)
        expect(page.locator(".remake-summary")).to_contain_text("跟随原片")
        mode.select_option("auto")
        expect(mode_tip).to_contain_text("用完整选段作参考")
        expect(audio_tip).to_contain_text("旁白仍用旁白")
        voice.uncheck()
        page.locator(".remake-actions").get_by_role("button", name="上一步").click()
        advance.click()
        expect(voice).not_to_be_checked()
        for field, value in ((mode, "idea"), (mode, "montage")):
            field.select_option(value)
            for option in (music, singing, voice):
                expect(option).to_be_visible()
                expect(option).not_to_be_checked()
                expect(option).to_be_disabled()
            field.select_option("auto")
            expect(music).to_be_checked()
            expect(singing).to_be_checked()
            expect(voice).not_to_be_checked()
        music.uncheck()
        expect(singing).not_to_be_checked()
        expect(singing).to_be_disabled()
        music.check()
        expect(singing).not_to_be_checked()
        expect(singing).to_be_enabled()
        expect(controls).to_contain_text("优先保留原配乐")
        page.screenshot(path=OUT / f"music-{width}.png", animations="disabled")
        orientation.select_option("portrait")
        controls.get_by_label("原片起点").fill("2")
        controls.get_by_label("原片终点").fill("14")
        controls.get_by_label("成片时长").fill("10")
        controls.get_by_label("补充要求").fill("保留开场节奏")
        advance.click()
        result = page.locator(".remake-sound-result")
        expect(result).to_contain_text("跟随原片 · 优先保留原配乐")
        expect(result).to_contain_text("新音色配音 · 曲库配乐")
        assert len(submissions) == 1
        assert submissions[0]["remake"] == dict(mode="auto", audio="auto", reuseMusic=True,
                                               reuseVoice=False, reuseSinging=False, start=2, end=14,
                                               orientation="portrait", seconds=10, preview=False,
                                               instruction="保留开场节奏")
        assert not errors, errors
        print("Verified", width)
    except Exception:
        print(errors, page.locator("body").inner_text()[-600:])
        page.screenshot(path=OUT / f"failed-{width}.png")
        raise
    finally:
        page.close()


with sync_playwright() as pw:
    browser = pw.chromium.launch(headless=True, executable_path=os.getenv("BROWSER_EXECUTABLE"))
    check(browser, 1280, 800, preview="new")
    check(browser, 320, 680, preview="expired")
    check(browser, 390, 844, preview="boundary")
    if "--preview-only" in sys.argv:
        browser.close()
        sys.exit(0)
    check(browser, 1280, 720, card=True, empty_photo=True)
    check(browser, 390, 844, card=True)
    check(browser, 414, 896, card=True, opt_out=True, empty_photo=True)
    check(browser, 1366, 768, card=True, fallback_supported=False)
    check(browser, 1440, 900)
    check(browser, 1280, 720)
    check(browser, 390, 844)
    check(browser, 1280, 720, preserve=True)
    check(browser, 390, 844, preserve=True)
    browser.close()
