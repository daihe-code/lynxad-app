package com.lynx.ad.modules.billing.application;

import static org.junit.jupiter.api.Assertions.*;
import static com.lynx.ad.modules.billing.application.ContractCatalog.*;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContractCatalogTest {
    @Test void publishedPricesAndPointsMatchAllSevenTiers() {
        assertEquals(List.of(19900,89900,249900,699900,349900,649900,1199900),items().stream().map(Sku::monthFen).toList());
        assertEquals(List.of(226860,1024860,2848860,7978860,3988860,7408860,13678860),items().stream().map(Sku::yearFen).toList());
        assertEquals(List.of(11000L,35000L,200000L,600000L,250000L,450000L,850000L),items().stream().map(Sku::monthlyPoints).toList());
        assertEquals(List.of(1,1,1,1,3,5,10),items().stream().map(Sku::members).toList());
        assertFalse(require("P0").monitoring());
        assertFalse(canUpgrade(require("P2"),require("E2")));
    }

    @Test void originalCalendarAnchorSurvivesFebruaryAndTheAnnualBoundary() {
        Instant jan31=Instant.parse("2028-01-31T06:00:00Z");
        assertEquals(Instant.parse("2028-02-29T06:00:00Z"),monthBoundary(jan31,31,1));
        assertEquals(Instant.parse("2028-03-31T06:00:00Z"),monthBoundary(jan31,31,2));
        assertEquals(Instant.parse("2029-01-31T06:00:00Z"),monthBoundary(jan31,31,12));
        assertEquals(Instant.parse("2028-03-31T06:00:00Z"),monthBoundary(monthBoundary(jan31,31,1),31,1));
    }

    @Test void upgradeChargesActualRemainingTimeAndOnlyAddsCurrentMonthProratedPoints(){
        Instant start=Instant.parse("2026-04-01T00:00:00Z"),at=start.plusSeconds(18*86400L),end=start.plusSeconds(30*86400L);
        var month=upgrade(require("P2"),require("P3"),Term.MONTH,9500,start,end,at,0);
        assertEquals(new Upgrade(180000,160000),month);
        var year=upgrade(require("P2"),require("P3"),Term.YEAR,9500,start,end,at,9);
        assertEquals(new Upgrade(4018500,160000),year);
        assertEquals(new Upgrade(156,53),
                upgrade(require("P0"),require("P1"),Term.MONTH,9500,start,end,end.minusSeconds(5780),0));
    }
}
