package com.lynx.ad.modules.agentops.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.*;

/** Only real, same-day, consecutive ad reports can authorize a short-window pause. */
record RunawayWindow(BigDecimal startCost, BigDecimal startRevenue, BigDecimal cost, BigDecimal revenue,
                     Instant fetchedAt, boolean verified) {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static Instant instant(String value) { return OffsetDateTime.parse(value).toInstant(); }

    static RunawayWindow read(JsonNode report, OptimizationRules rules) {
        return inspect(report,rules).window();
    }

    // Keep execution eligibility independent of the merchant-facing wording.
    private enum Gap { MISSING_NET, NET_DECREASED, READ_TIMING, OLD_SAMPLE }
    record Assessment(RunawayWindow window, String reason) {
        Assessment(String reason) { this(null,reason); }
    }
    static Assessment inspect(JsonNode report, OptimizationRules rules) {
        if (!"DELIVERING".equals(report.path("plan_status").asText())) return new Assessment("计划未投放");
        if (!report.path("complete").asBoolean()) return new Assessment("未查到当日消耗");
        String interval="最近 "+rules.runawayMinutes()+" 分钟";
        try {
            var end=instant(report.path("observed_at").asText());
            var cutoff=end.minusSeconds(60L*rules.runawayMinutes());
            var samples=report.path("rule_samples");
            if(!samples.isArray() || samples.isEmpty())return new Assessment("还没有每分钟的消耗记录");
            var latest=samples.get(samples.size()-1);
            var boundary=latest.hasNonNull("fetched_at")
                ?instant(latest.path("fetched_at").asText()).minusSeconds(60L*rules.runawayMinutes()):cutoff;
            int start=-1;
            for (int i=0;i<samples.size();i++) {
                var at=instant(samples.get(i).path("at").asText());
                if (!at.isAfter(cutoff) && !at.isBefore(cutoff.minusSeconds(90))) start=i;
            }
            if (start<0) return new Assessment(instant(samples.get(0).path("at").asText()).isAfter(cutoff)
                ?"连续记录还没满 "+rules.runawayMinutes()+" 分钟":interval+"缺少起始消耗记录");
            BigDecimal firstCost=null, firstNet=null, lastCost=null, lastNet=null;
            Instant last=null, fetched=null;
            Gap gap=null;
            for (int i=start;i<samples.size();i++) {
                var sample=samples.get(i);
                var at=instant(sample.path("at").asText());
                if (!at.atZone(ZONE).toLocalDate().equals(end.atZone(ZONE).toLocalDate()) || at.isAfter(end)
                        || last!=null && (!at.isAfter(last) || at.isAfter(last.plusSeconds(150)))) return new Assessment(interval+"的消耗记录不连续");
                var cost=new BigDecimal(sample.path("spend").asText());
                var net=sample.hasNonNull("revenue")?new BigDecimal(sample.path("revenue").asText()):null;
                if (cost.signum()<0) return new Assessment("千川报表出现负数消耗");
                if (lastCost!=null && cost.compareTo(lastCost)<0) return new Assessment("千川返回的当日累计消耗比上次少");
                var read=sample.hasNonNull("fetched_at")?instant(sample.path("fetched_at").asText()):null;
                if (i==start) {
                    firstCost=cost; firstNet=net;
                }
                // Polls can drift. Don't attribute spend from an extra interval to the selected window.
                // Keep all possibly in-window revenue, even for the partially covered first interval.
                if (fetched!=null && fetched.isBefore(boundary) && rules.runawayMinutes()>1) firstCost=cost;
                if (net==null) gap=Gap.MISSING_NET;
                else if (net.signum()<0 || lastNet!=null && net.compareTo(lastNet)<0) gap=Gap.NET_DECREASED;
                else if (read==null || read.isAfter(at.plusSeconds(30)) || read.isBefore(at.minusSeconds(90))
                        || i==start && (read.isAfter(boundary.plusSeconds(30)) || read.isBefore(boundary.minusSeconds(90)))
                        || rules.runawayMinutes()==1 && i==start && read.isBefore(boundary.minusSeconds(15))
                        || fetched!=null && (!read.isAfter(fetched) || read.isAfter(fetched.plusSeconds(90)))
                        || !at.atZone(ZONE).toLocalDate().equals(read.atZone(ZONE).toLocalDate())) gap=Gap.READ_TIMING;
                last=at; lastCost=cost; lastNet=net; fetched=read;
            }
            if (last==null || last.isBefore(end.minusSeconds(90))) return new Assessment("最新消耗记录已超过 90 秒");
            if (!end.equals(last)) gap=Gap.OLD_SAMPLE;
            var window=new RunawayWindow(firstCost,firstNet,lastCost,lastNet,fetched,gap==null);
            return new Assessment(window,gap==null?null:switch(gap) {
                case MISSING_NET -> interval+"有报表未返回净成交金额";
                case NET_DECREASED -> "净成交金额为负或比上次少";
                case READ_TIMING -> interval+"未能按时读到每分钟的报表";
                case OLD_SAMPLE -> "还没有本次检查的消耗记录";
            });
        } catch (DateTimeException | NumberFormatException e) {
            return new Assessment("报表中的时间或金额格式有误");
        }
    }

    BigDecimal spend() { return cost.subtract(startCost); }

    boolean triggered(OptimizationRules rules) {
        return verified && spend().compareTo(rules.runawaySpend())>=0
            && revenue.subtract(startRevenue).compareTo(spend().multiply(rules.roiFloor()))<0;
    }

    boolean confirmed(OptimizationRules rules, BigDecimal latestCost, BigDecimal latestNet, Instant latestRead) {
        return triggered(rules) && latestRead!=null && latestCost!=null
            && latestRead.isAfter(fetchedAt) && !latestRead.isAfter(fetchedAt.plusSeconds(60))
            && latestCost.compareTo(cost)>=0 && latestNet!=null && latestNet.compareTo(revenue)>=0
            && latestNet.subtract(startRevenue).compareTo(latestCost.subtract(startCost).multiply(rules.roiFloor()))<0;
    }
}
