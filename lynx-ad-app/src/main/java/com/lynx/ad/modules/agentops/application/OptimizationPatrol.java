package com.lynx.ad.modules.agentops.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Project independent evidence into the same six domains for details and historical summaries. */
public final class OptimizationPatrol {
    private OptimizationPatrol() {}
    public record Check(String code, String scope, String status, String result, Instant lastSuccessAt,
                        Instant dataAsOf, Instant fetchedAt) {}

    public static List<Check> checks(JsonNode report, String stopReason, boolean frozen) {
        var r=report==null?com.fasterxml.jackson.databind.node.MissingNode.getInstance():report;
        var planAt=at(r,"plan_checked_at"); var fetched=at(r,"fetched_at"); var asOf=at(r,"source_as_of");
        var context=r.path("diagnostic_context");var objectAt=at(context,"fetched_at");
        var platformIssue=OptimizationRulesEvaluator.platformBlock(r.path("platform_status").asText());
        boolean products=context.path("products").isArray();
        boolean objects=context.path("tasks").isArray();
        boolean spend=r.path("complete").asBoolean() && r.hasNonNull("daily_spend") && fetched!=null;
        boolean mature=r.hasNonNull("actual_net_roi") && r.path("diagnostics_ready").asBoolean();
        boolean growth=r.path("growth_ready").asBoolean();
        boolean shortWindow=r.path("short_window_ready").asBoolean();
        var findings=context.path("delivery_issues");
        String businessStop=stopReason!=null?stopReason:frozen?"经营规则暂未生效":null;
        return List.of(
            check("DELIVERY","投放可用性",stopReason,planAt,planAt,null,
                platformIssue!=null?"ISSUE":planAt==null?"WAITING":"PARTIAL",
                platformIssue!=null?platformIssue:planAt==null?"暂无可靠投放检查":products?"已读取计划及商品状态，未独立核验店铺、抖音号与 SKU":"已读取计划状态，关联对象尚未完整核验"),
            check("OBJECTS","素材与调控任务",stopReason,objects?objectAt:null,null,objects?objectAt:null,
                !findings.isEmpty()?"ISSUE":objects?"PARTIAL":"WAITING",
                !findings.isEmpty()?findings.size()+" 项关联异常，查看计划和素材数据":objects?"已读取独立任务状态；仅以返回的素材审核证据为准":"暂无可核实的素材与任务检查"),
            check("DATA","数据可靠性",stopReason,spend?fetched:null,asOf,fetched,spend?"PARTIAL":"WAITING",
                spend?"已取得当日实际消耗；不以报表读取时间代替成交、退款回传时间":"当日实际消耗尚未核实"),
            check("SPEND","消耗保护",businessStop,!frozen && spend?fetched:null,asOf,fetched,spend?(shortWindow?"CHECKED":"PARTIAL"):"WAITING",
                !spend?"等待可靠当天消耗，暂不执行保护":shortWindow?"当天消耗与分钟窗口均可检查；跑飞仍须核对成交":"当天消耗可用；分钟跑飞需可靠短窗数据，小时报表不能替代"),
            check("ROI","目标ROI保护",businessStop,!frozen && mature?planAt:null,null,null,mature?"CHECKED":"WAITING",
                mature?"已取得可判断的成熟净成交ROI窗口":"样本或成交回传尚不足以判断，继续观察"),
            check("GROWTH","增长机会洞察",businessStop,!frozen && growth?planAt:null,null,null,
                growth?"CHECKED":"WAITING",growth?"已检查增长条件；新增投入仍须逐次确认":
                    r.path("sample_observation").asBoolean()?"样本较少，继续观察，暂不新增投入":"依赖数据或风险账本尚未核齐，暂不放行新增投入")
        );
    }

    private static Check check(String code,String scope,String blocker,Instant successful,Instant dataAsOf,Instant fetched,String status,String result) {
        return new Check(code,scope,blocker==null?status:"STOPPED",blocker==null?result:blocker,successful,dataAsOf,fetched);
    }
    private static Instant at(JsonNode node,String key) {
        try{return Instant.parse(node.path(key).asText());}
        catch(DateTimeParseException ignored){return null;}
    }
}
