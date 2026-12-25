package com.lynx.ad.modules.billing.domain.model;

public enum PlanCode {
    BASIC(1, "基础版"),
    PROFESSIONAL(2, "专业版"),
    FLAGSHIP(3, "旗舰版"),
    P0(1,"个人体验版"), P1(2,"个人入门版"), P2(3,"个人专业版"), P3(4,"个人高阶版"),
    E1(1,"团队标准版"), E2(2,"团队高阶版"), E3(3,"团队尊享版");

    public boolean teamPlan() { return this == E1 || this == E2 || this == E3; }

    public boolean contractSku() { return this != BASIC && this != PROFESSIONAL && this != FLAGSHIP; }

    private final int rank;
    private final String displayName;

    PlanCode(int rank, String displayName) {
        this.rank = rank;
        this.displayName = displayName;
    }

    public int rank() {
        return rank;
    }

    public String displayName() {
        return displayName;
    }

    public boolean higherThan(PlanCode other) {
        return other != null && rank > other.rank;
    }

    public boolean lowerThan(PlanCode other) {
        return other != null && rank < other.rank;
    }

    public static PlanCode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return PlanCode.valueOf(raw.trim().toUpperCase());
    }
}
