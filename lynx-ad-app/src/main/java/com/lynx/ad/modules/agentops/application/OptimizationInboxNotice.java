package com.lynx.ad.modules.agentops.application;

import java.util.Objects;

/** Inbox copy describes what was verified, without treating a recommendation as a platform action. */
public record OptimizationInboxNotice(String title, String body) {
    public static final String LEGACY_MANUAL_HOLD = "用户正在手动操作计划，自动调控已暂停";
    private static final String LEGACY_SPEND_PAUSE = "：当天消耗达到保护金额。已通过平台结果回查。";

    public static OptimizationInboxNotice hold(String planName, String reason) {
        if (LEGACY_MANUAL_HOLD.equals(reason)) {
            return new OptimizationInboxNotice("手动操作触发盯盘复核",
                    "转投等手动操作会让盯盘暂缓自动提交投放操作。这条通知未记录具体操作，不代表广告已停投或盯盘已关闭。");
        }
        String explanation = switch (Objects.toString(reason, "")) {
            case "检测到千川后台或人工变更，已暂停自动调控，请核查并重新授权" -> "检测到投放设置发生变化，请核对配置后重新授权。";
            case "用户在全店中心暂停了自动调控；继续采集和生成建议" -> "你在全店中心关闭了自动执行，盯盘仍会采集数据和提供建议。";
            case "自动操作结果不明确，请到盯盘中心核查后重新授权" -> "有操作未得到平台确认，请先核对结果，再重新授权。";
            case "已人工核查结果，需重新授权自动调控" -> "已完成人工核查，重新授权后才会自动执行后续操作。";
            default -> reason == null || reason.isBlank() ? "请核对这条计划的盯盘配置。" : sentence(reason);
        };
        return new OptimizationInboxNotice("盯盘暂缓自动执行",
                plan(planName) + "暂缓自动提交投放操作，不代表广告已停投。" + explanation);
    }

    public static OptimizationInboxNotice execution(String planName, String kind, String cause, String status,
                                                       String evidence, String error) {
        String action = switch (Objects.toString(kind, "")) {
            case "PAUSE" -> "暂停投放";
            case "ENABLE" -> "恢复投放";
            case "BUDGET" -> "调整日预算";
            case "ROI" -> "调整目标 ROI";
            case "BOOST" -> "一键起量";
            case "MATERIAL_FOLLOW" -> "素材追投";
            case "MATERIAL_GENERATE" -> "生成素材";
            case "MATERIAL_ADD" -> "添加素材";
            case "MATERIAL_REMOVE" -> "移除素材";
            case "PRODUCT_ADD" -> "添加商品";
            case "PRODUCT_REMOVE" -> "移除商品";
            default -> "执行盯盘操作";
        };
        String subject = plan(planName);
        boolean protection = "PAUSE".equals(kind) && "DAILY_LIMIT".equals(cause);
        boolean runaway = "PAUSE".equals(kind) && "RUNAWAY".equals(cause);
        if ("SUCCEEDED".equals(status)) {
            if (protection) return spendPause(planName, evidence);
            if (runaway) return new OptimizationInboxNotice("跑飞拦截已暂停投放",
                    subject + "已核实暂停。" + (evidence == null ? "" : evidence));
            String result = switch (Objects.toString(kind, "")) {
                case "PAUSE" -> "已暂停投放";
                case "ENABLE" -> "已恢复投放";
                case "BUDGET" -> "日预算已调整";
                case "ROI" -> "目标 ROI 已调整";
                default -> "已完成" + action;
            };
            return new OptimizationInboxNotice(result, subject + result + "，平台已核实。");
        }
        if ("UNKNOWN".equals(status)) {
            return new OptimizationInboxNotice(action + "结果待核对",
                    subject + "已发起" + action + "，平台结果尚未确认，不会重复提交。请查看盯盘记录核对。");
        }
        if ("ACKNOWLEDGED".equals(status)) {
            return new OptimizationInboxNotice("已人工核对：" + action,
                    subject + "的平台状态已人工核对，不代表原操作执行成功。");
        }
        String title = (protection || runaway) && "FAILED".equals(status)
                ? (runaway ? "跑飞拦截暂停未成功" : "消耗保护暂停未成功") : "未执行：" + action;
        return new OptimizationInboxNotice(title, subject + "未执行" + action + "。"
                + (error == null || error.isBlank() ? "请查看盯盘记录。" : sentence(error)));
    }

    /** Read-time compatibility only: old messages keep the same IDs, links and unread status. */
    public static OptimizationInboxNotice display(String type, String title, String body) {
        if ("OPTIMIZATION_TAKEOVER".equals(type) && "自动调控已暂停".equals(title)) return hold(null, body);
        if ("OPTIMIZATION_EXECUTION".equals(type)) {
            if ("自动调控已生效".equals(title)) {
                if (body != null && body.endsWith(LEGACY_SPEND_PAUSE)) {
                    return spendPause(body.substring(0, body.length() - LEGACY_SPEND_PAUSE.length()), null);
                }
                return new OptimizationInboxNotice("盯盘操作已核实", body);
            }
            if ("自动调控未执行".equals(title)) return new OptimizationInboxNotice("盯盘操作未执行", body);
            if ("自动调控已失效".equals(title)) return new OptimizationInboxNotice("盯盘操作已失效", body);
            if ("自动调控结果待人工核查".equals(title)) return new OptimizationInboxNotice("盯盘操作结果待核对", body);
        }
        return new OptimizationInboxNotice(title, body);
    }

    private static OptimizationInboxNotice spendPause(String planName, String evidence) {
        String amount = evidence != null && evidence.startsWith("当天消耗 ¥") && evidence.contains("保护金额 ¥")
                ? sentence(evidence) : "当天消耗达到保护金额。";
        return new OptimizationInboxNotice("消耗保护：已暂停投放",
                plan(planName) + "已暂停投放，平台已核实。" + amount + "这次暂停的是广告投放，不是盯盘规则。");
    }

    private static String plan(String name) {
        return name == null || name.isBlank() ? "这条计划" : "计划「" + name + "」";
    }

    private static String sentence(String text) {
        return text.endsWith("。") || text.endsWith("！") || text.endsWith("？") ? text : text + "。";
    }
}
