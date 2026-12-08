package com.myzhgjb.approvalgateway.domain;

/**
 * 审批三态决策。注意是"三态"，不是"通过/驳回"两态——
 * 很多真实场景既不是通过也不是驳回，而是"改完再来"。
 */
public enum Decision {

    APPROVE("批准", "APPROVED"),
    REJECT("驳回", "REJECTED"),
    REQUEST_CHANGES("要求修改", "CHANGES_REQUESTED");

    private final String label;
    private final String resultStatus;

    Decision(String label, String resultStatus) {
        this.label = label;
        this.resultStatus = resultStatus;
    }

    public String getLabel() {
        return label;
    }

    public String getResultStatus() {
        return resultStatus;
    }

    public static Decision of(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("决策不能为空");
        }
        String v = raw.trim().toUpperCase();
        for (Decision d : values()) {
            if (d.name().equals(v) || d.resultStatus.equals(v)) {
                return d;
            }
        }
        throw new IllegalArgumentException("未知决策: " + raw);
    }
}
