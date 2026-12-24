package com.lynx.ad.modules.agentops.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.StringJoiner;

/** Project independent evidence into the same six domains for details and historical summaries. */
public final class OptimizationPatrol {
    private OptimizationPatrol() {}
    public record Check(String code, String scope, String status, String result, Instant lastSuccessAt,
                        Instant dataAsOf, Instant fetchedAt) {}

    public static List<Check> checks(JsonNode report, String stopReason, boolean frozen, OptimizationRules rules) {
        var r=report==null?com.fasterxml.jackson.databind.node.MissingNode.getInstance():report;
        var planAt=at(r,"plan_checked_at"); var fetched=at(r,"fetched_at"); var asOf=at(r,"source_as_of");
        var context=r.path("diagnostic_context");
        var platformIssue=OptimizationRulesEvaluator.platformBlock(r.path("platform_status").asText());
        boolean paused="PAUSED".equals(r.path("plan_status").asText());
        boolean delivering="DELIVERING".equals(r.path("plan_status").asText());
        boolean spend=r.path("complete").asBoolean() && r.hasNonNull("daily_spend") && fetched!=null;
        boolean mature=r.hasNonNull("actual_net_roi") && r.path("diagnostics_ready").asBoolean();
        boolean growth=r.path("growth_ready").asBoolean();
        String businessStop=stopReason!=null?stopReason:frozen?"盯盘规则未运行，本轮只查基础信息。":null;
        String idle=paused?"暂停期间":"未投放时";
        String status=paused?"计划已暂停":delivering?"计划正在投放":"计划未在投放";
        boolean products=!context.path("products").isEmpty();
        return List.of(
            check("DELIVERY","投放可用性",stopReason,planAt,planAt,null,
                platformIssue!=null?"ISSUE":planAt==null?"WAITING":"PARTIAL",
                platformIssue!=null?platformIssue:planAt==null?"还没查到千川计划状态，请稍后刷新。":
                    "千川显示"+status+"。"+(products?"已查商品，":"本项")+"不单独检查店铺和抖音号。"),
            objectCheck(context,stopReason,paused),
            check("DATA","数据可靠性",stopReason,spend?fetched:null,asOf,fetched,spend?"PARTIAL":"WAITING",
                !spend?"本轮没查到当日消耗，请稍后刷新。":r.hasNonNull("daily_net_revenue")?
                    "已读到当日消耗和净成交金额。报表读取时间不是成交更新时间。":"已读到当日消耗，千川报表未返回净成交金额。"),
            spendCheck(r,rules,businessStop,spend,asOf,fetched),
            check("ROI","目标ROI保护",businessStop,!frozen && mature && delivering?planAt:null,null,null,mature && delivering?"CHECKED":"WAITING",
                !delivering?(paused?"恢复":"开始")+"投放后，按整小时的消耗和净成交金额计算 ROI。":mature?"已计算净成交 ROI，并与目标值对比。":roiWait(r)),
            check("GROWTH","增长机会洞察",businessStop,!frozen && growth && delivering?planAt:null,null,null,
                growth && delivering?"CHECKED":"WAITING",!delivering?idle+"不建议追加预算。":
                    growth?"已检查增长机会，追加预算仍需你确认。":growthWait(r))
        );
    }

    private static Check spendCheck(JsonNode r,OptimizationRules rules,String blocker,boolean spend,Instant asOf,Instant fetched) {
        String wait=null;
        if (!"DELIVERING".equals(r.path("plan_status").asText())) {
            String duration=rules==null?"连续的":" "+rules.runawayMinutes()+" 分钟的";
            wait=("PAUSED".equals(r.path("plan_status").asText())?"暂停期间不记录每分钟消耗。恢复投放后重新收集":"开始投放后收集")
                +duration+"消耗和净成交数据，再判断是否跑飞。";
        } else if (r.path("execution_pending").asBoolean()) {
            wait="上次操作的结果还没确认。确认前不重复执行暂停。";
        } else if (!spend) {
            wait="没查到当日消耗，暂时无法按金额或跑飞规则暂停计划。";
        }
        if (wait!=null) return check("SPEND","消耗保护",blocker,null,asOf,fetched,"WAITING",wait);
        var reason=rules==null?"还没设置跑飞拦截时长":RunawayWindow.inspect(r,rules).reason();
        return check("SPEND","消耗保护",blocker,blocker==null?fetched:null,asOf,fetched,reason==null?"CHECKED":"PARTIAL",
            reason==null?"已检查当日消耗和最近 "+rules.runawayMinutes()+" 分钟的消耗、净成交金额。":
                reason+"，暂不判断跑飞。当日消耗仍按设定金额检查。");
    }

    private static String roiWait(JsonNode report) {
        if (report.path("execution_pending").asBoolean()) return "正在确认上次操作结果，本轮不判断 ROI。";
        if (!report.hasNonNull("actual_net_roi")) {
            var observation=report.path("delivery_observation");
            if (observation.hasNonNull("effective_millis") && observation.path("effective_millis").asLong()<java.time.Duration.ofHours(4).toMillis())
                return "有效投放还没满 4 小时，先看是否有曝光和消耗，暂不判断 ROI。";
            if (observation.hasNonNull("had_volume") && !observation.path("had_volume").asBoolean())
                return "还没看到曝光或消耗，暂时算不出 ROI。";
            return "还没收到连续整小时的有效消耗和净成交数据，暂不判断 ROI。";
        }
        if (report.hasNonNull("strategy_approved") && !report.path("strategy_approved").asBoolean())
            return "已算出净成交 ROI，系统还未启用这套判断规则。";
        return "已算出净成交 ROI，但用于对比的消耗数据还不够，暂不建议调整。";
    }

    private static String growthWait(JsonNode report) {
        var context=report.path("diagnostic_context");
        if (report.path("execution_pending").asBoolean()) return "上次操作还没确认结果，暂不建议追加预算。";
        if (report.path("sample_observation").asBoolean()) return "近期消耗还没达到分析要求，暂不建议追加预算。";
        if (!context.path("supply_ready").asBoolean()) return "还不能确认所有商品都有库存且能投放，暂不建议追加预算。";
        if (!context.path("task_risk_known").asBoolean()) return "独立调控任务可能继续消耗，暂不建议追加预算。";
        if (!context.path("ledger_verified").asBoolean()) return "还不能确认今天在其他渠道追加了多少预算，暂不建议追加预算。";
        return "还没完成投入风险和投放效果对比，暂不建议追加预算。";
    }

    private static Check objectCheck(JsonNode context,String stopReason,boolean paused) {
        var findings=context.path("delivery_issues");
        var fetched=at(context,"fetched_at");
        if (!findings.isEmpty()) {
            return check("OBJECTS","素材与调控任务",stopReason,fetched,null,fetched,"ISSUE",
                findings.path(0).path("evidence").asText(findings.path(0).path("title").asText("请检查商品库存和素材审核结果。"))
                    +(findings.size()>1?"另有 "+(findings.size()-1)+" 项异常。":""));
        }
        if (paused && context.isEmpty()) return check("OBJECTS","素材与调控任务",stopReason,null,null,null,"WAITING",
            "暂停期间不查素材审核。独立任务请到调控工具查看。");
        boolean audited=context.path("material_audit_checked").asBoolean();
        var tasks=context.path("tasks");
        // Earlier snapshots could contain an empty array when the request failed.
        // A false risk flag can also mean a running task, not a failed check.
        boolean read=tasks.isArray() && context.hasNonNull("task_risk_known");
        int running=0, unknown=0;
        if (read) {
            for (var task:tasks) {
                switch (task.path("task_status").asText()) {
                    case "PROCESSING" -> running++;
                    case "FROZEN","OFFLINE_TIME","OFFLINE_BUDGET","DELETED" -> {}
                    default -> unknown++;
                }
            }
        }
        var result=new StringJoiner("；");
        result.add(audited?"素材审核已通过":"没查到全部素材的审核结果，请到素材中心查看");
        if (!read) result.add("没查到调控任务列表，请到调控工具查看");
        else if (running==0 && unknown==0) result.add("暂无进行中的调控任务");
        if (running>0) result.add(running+" 项调控任务进行中");
        if (unknown>0) result.add(unknown+" 项调控任务无法确认是否在运行，请到调控工具查看");
        String status=audited && read && unknown==0 ? "CHECKED" : audited || read ? "PARTIAL" : "WAITING";
        return check("OBJECTS","素材与调控任务",stopReason,audited || read?fetched:null,null,fetched,status,result.toString());
    }

    private static Check check(String code,String scope,String blocker,Instant successful,Instant dataAsOf,Instant fetched,String status,String result) {
        return new Check(code,scope,blocker==null?status:"STOPPED",blocker==null?result:blocker,successful,dataAsOf,fetched);
    }
    private static Instant at(JsonNode node,String key) {
        try{return Instant.parse(node.path(key).asText());}
        catch(DateTimeParseException ignored){return null;}
    }
}
