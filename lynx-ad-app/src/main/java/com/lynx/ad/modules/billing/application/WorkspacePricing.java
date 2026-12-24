package com.lynx.ad.modules.billing.application;

import com.lynx.ad.common.exception.BizException;
import com.lynx.ad.modules.billing.domain.model.PlanCode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "lynx.ad.workspace-pricing")
public class WorkspacePricing {
    static final String MEDIA_V5="cny-004-media-v5";
    public static final String RATE_VERSION="cny-004-media-v6";
    public static boolean usesImageTier(String version) {
        return MEDIA_V5.equals(version) || RATE_VERSION.equals(version);
    }
    static long costPoints(BigDecimal billableCny){
        if(billableCny.signum()<0)throw new IllegalArgumentException("Negative billable usage");
        return billableCny.divide(new BigDecimal("0.004"),0,java.math.RoundingMode.CEILING).longValueExact();
    }
    private static final long SECOND_720=costPoints(new BigDecimal("0.48"));
    private static final long IMAGE_PRICE=MediaCost.image("0.20");
    public static final String VIDEO_SECOND = "video_second";
    public static final String IMAGE_UNIT = "image_unit";
    public static final String REMAKE_720P_SECOND = "remake_720p_second";
    public static final String REMAKE_1080P_SECOND = "remake_1080p_second";
    // Stable product IDs. Only new orders use this catalog; previous orders keep their original snapshots.
    private static final List<RechargeOption> RECHARGE_OPTIONS = List.of(
            new RechargeOption("TOPUP_120_V41",12_000,9_600,12),
            new RechargeOption("TOPUP_360_V41",36_000,28_800,12),
            new RechargeOption("TOPUP_1200_V41",120_000,96_000,12));

    private boolean enabled;
    private Map<String, Integer> childSeats = new LinkedHashMap<>(Map.of("trial", 2, "basic", 0, "professional", 3, "flagship", 10));
    private Map<String, Long> periodPoints = new LinkedHashMap<>(Map.of("basic", 2000L, "professional", 3000L, "flagship", 5000L));
    private Map<String, Long> generationPoints = new LinkedHashMap<>(Map.of("video", 240L, "image", 15L,
            "native_image_text", 60L, "title", 1L, VIDEO_SECOND, SECOND_720, IMAGE_UNIT, IMAGE_PRICE,
            REMAKE_720P_SECOND, SECOND_720, REMAKE_1080P_SECOND, 60L));

    public record RechargeOption(String code, int priceFen, long points, int validityMonths) {}
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Map<String, Integer> getChildSeats() { return childSeats; }
    public void setChildSeats(Map<String, Integer> value) { childSeats = value; }
    public Map<String, Long> getPeriodPoints() { return periodPoints; }
    public void setPeriodPoints(Map<String, Long> value) { periodPoints = value; }
    public Map<String, Long> getGenerationPoints() { return generationPoints; }
    public void setGenerationPoints(Map<String, Long> value) { generationPoints = value; }
    public int seats(String plan) { var sku=contractSku(plan);return sku==null?Math.max(0,childSeats.getOrDefault(plan.toLowerCase(Locale.ROOT),0)):sku.members()-1; }
    public long points(String plan) { var sku=contractSku(plan);return sku==null?Math.max(0,periodPoints.getOrDefault(plan.toLowerCase(Locale.ROOT),0L)):sku.monthlyPoints(); }
    private ContractCatalog.Sku contractSku(String plan) {
        try{return ContractCatalog.find(PlanCode.parse(plan));}catch(IllegalArgumentException ignored){return null;}
    }
    public BigDecimal rate(String type) {
        if (MediaCost.HAPPY.equals(type) || MediaCost.NARRATION.equals(type))
            return BigDecimal.ONE; // converted once per film or soundtrack
        if (MediaCost.FLEX.equals(type)) return BigDecimal.valueOf(
                MediaCost.video("happywan-prime",1080,BigDecimal.ZERO,BigDecimal.ONE)).max(rate(VIDEO_SECOND));
        Long rate = generationPoints.get(type);
        if (rate == null || rate <= 0) throw new IllegalStateException("Missing or invalid generation rate for " + type);
        return BigDecimal.valueOf(rate);
    }
    public List<RechargeOption> options() {
        return RECHARGE_OPTIONS;
    }

    public RechargeOption rechargeQuote(int priceFen) {
        return RECHARGE_OPTIONS.stream().filter(sku -> sku.priceFen() == priceFen).findFirst().orElseThrow(WorkspacePricing::invalidRecharge);
    }

    RechargeOption rechargeOption(String code) {
        return RECHARGE_OPTIONS.stream().filter(sku -> sku.code().equals(code)).findFirst().orElseThrow(WorkspacePricing::invalidRecharge);
    }

    private static BizException invalidRecharge() {
        return new BizException(1001,"请选择当前积分包：¥120、¥360 或 ¥1,200");
    }

    long pointsForLegacyPrice(PlanCode code, int listPriceFen) {
        return switch (code) {
            case BASIC -> listPriceFen == 29_900 ? 3_000 : points(code.name());
            case PROFESSIONAL -> listPriceFen == 79_900 ? 9_000 : points(code.name());
            case FLAGSHIP -> listPriceFen == 299_900 ? 30_000 : points(code.name());
            default -> throw new IllegalArgumentException("New orders use the original contract grant schedule");
        };
    }
}
