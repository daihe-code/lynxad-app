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
        if (!report.path("complete").asBoolean() || !"DELIVERING".equals(report.path("plan_status").asText())) return null;
        try {
            var end=instant(report.path("observed_at").asText());
            var cutoff=end.minusSeconds(60L*rules.runawayMinutes());
            var samples=report.path("rule_samples");
            if(!samples.isArray() || samples.isEmpty())return null;
            var latest=samples.get(samples.size()-1);
            var boundary=latest.hasNonNull("fetched_at")
                ?instant(latest.path("fetched_at").asText()).minusSeconds(60L*rules.runawayMinutes()):cutoff;
            int start=-1;
            for (int i=0;i<samples.size();i++) {
                var at=instant(samples.get(i).path("at").asText());
                if (!at.isAfter(cutoff) && !at.isBefore(cutoff.minusSeconds(90))) start=i;
            }
            if (start<0) return null;
            BigDecimal firstCost=null, firstNet=null, lastCost=null, lastNet=null;
            Instant last=null, fetched=null;
            boolean verified=true;
            for (int i=start;i<samples.size();i++) {
                var sample=samples.get(i);
                var at=instant(sample.path("at").asText());
                if (!at.atZone(ZONE).toLocalDate().equals(end.atZone(ZONE).toLocalDate()) || at.isAfter(end)
                        || last!=null && (!at.isAfter(last) || at.isAfter(last.plusSeconds(150)))) return null;
                var cost=new BigDecimal(sample.path("spend").asText());
                var net=sample.hasNonNull("revenue")?new BigDecimal(sample.path("revenue").asText()):null;
                if (cost.signum()<0 || lastCost!=null && cost.compareTo(lastCost)<0) return null;
                var read=sample.hasNonNull("fetched_at")?instant(sample.path("fetched_at").asText()):null;
                if (i==start) {
                    firstCost=cost; firstNet=net;
                }
                // Polls can drift. Don't attribute spend from an extra interval to the selected window.
                // Keep all possibly in-window revenue, even for the partially covered first interval.
                if (fetched!=null && fetched.isBefore(boundary) && rules.runawayMinutes()>1) firstCost=cost;
                if (net==null || net.signum()<0 || lastNet!=null && net.compareTo(lastNet)<0
                        || read==null || read.isAfter(at.plusSeconds(30)) || read.isBefore(at.minusSeconds(90))
                        || i==start && (read.isAfter(boundary.plusSeconds(30)) || read.isBefore(boundary.minusSeconds(90)))
                        || rules.runawayMinutes()==1 && i==start && read.isBefore(boundary.minusSeconds(15))
                        || fetched!=null && (!read.isAfter(fetched) || read.isAfter(fetched.plusSeconds(90)))
                        || !at.atZone(ZONE).toLocalDate().equals(read.atZone(ZONE).toLocalDate())) verified=false;
                last=at; lastCost=cost; lastNet=net; fetched=read;
            }
            if (last==null || last.isBefore(end.minusSeconds(90))) return null;
            return new RunawayWindow(firstCost,firstNet,lastCost,lastNet,fetched,verified && end.equals(last));
        } catch (DateTimeException | NumberFormatException e) {
            return null;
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
