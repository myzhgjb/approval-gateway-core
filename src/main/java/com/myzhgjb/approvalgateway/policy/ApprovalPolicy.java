package com.myzhgjb.approvalgateway.policy;

import org.springframework.stereotype.Component;

/**
 * 审批策略：动作类型 → 是否需要审批 + 需要什么角色。
 */
@Component
public class ApprovalPolicy {

    public record PolicyDecision(boolean approvalRequired, String requiredRole, String amountTier, String reason) {
    }

    public PolicyDecision evaluate(ActionType action, long amountCents) {
        String tier = tierOf(amountCents);
        if (action.getThresholdCents() <= 0) {
            return new PolicyDecision(true, action.getRequiredRole(), tier,
                    action.getLabel() + "属于高风险动作，不论金额都必须人工审批");
        }
        if (amountCents >= action.getThresholdCents()) {
            return new PolicyDecision(true, action.getRequiredRole(), tier,
                    "金额 " + yuan(amountCents) + " 元达到阈值 " + yuan(action.getThresholdCents())
                            + " 元，需 " + action.getRequiredRole() + " 审批");
        }
        return new PolicyDecision(false, action.getRequiredRole(), tier,
                "金额 " + yuan(amountCents) + " 元低于阈值 " + yuan(action.getThresholdCents())
                        + " 元，可自动放行");
    }

    public String tierOf(long amountCents) {
        if (amountCents >= 1_000_000L) {
            return "L3 大额";
        }
        if (amountCents >= 100_000L) {
            return "L2 中等";
        }
        return "L1 小额";
    }

    public static String yuan(long cents) {
        return String.format("%.2f", cents / 100.0);
    }
}
