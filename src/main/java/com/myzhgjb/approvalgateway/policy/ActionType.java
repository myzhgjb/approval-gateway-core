package com.myzhgjb.approvalgateway.policy;

/**
 * 需要门禁的动作类型。
 *
 * <p>每个动作有自己的"要谁批"和"多少钱以上必须批"。这张表是配置，
 * 不是散落在 if-else 里的魔法值——改审批口径只改这里。</p>
 */
public enum ActionType {

    CREATE_PURCHASE_ORDER("创建采购单", "采购经理", 500_000L),
    REFUND("发起退款", "财务主管", 100_000L),
    DELETE_ACCOUNT("注销账户", "合规负责人", 0L),
    BULK_EXPORT("批量导出客户数据", "数据管理员", 0L);

    private final String label;
    private final String requiredRole;
    /** 金额阈值（分），达到即必须审批；0 表示无论金额都要审批 */
    private final long thresholdCents;

    ActionType(String label, String requiredRole, long thresholdCents) {
        this.label = label;
        this.requiredRole = requiredRole;
        this.thresholdCents = thresholdCents;
    }

    public String getLabel() {
        return label;
    }

    public String getRequiredRole() {
        return requiredRole;
    }

    public long getThresholdCents() {
        return thresholdCents;
    }

    public static ActionType of(String raw) {
        if (raw == null || raw.isBlank()) {
            return CREATE_PURCHASE_ORDER;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知动作类型: " + raw);
        }
    }
}
