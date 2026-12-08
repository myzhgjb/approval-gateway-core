package com.myzhgjb.approvalgateway.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 被门禁拦下的 run 的状态机。
 *
 * <pre>
 * SUSPENDED ──► APPROVED ──► EXECUTED
 *     │           
 *     ├────────► REJECTED
 *     └────────► CHANGES_REQUESTED ──► SUSPENDED（改完重新提交）
 * </pre>
 */
public enum RunStage {

    /** 已挂起，等待人工决策 */
    SUSPENDED,
    /** 审批通过，等待恢复执行 */
    APPROVED,
    /** 已恢复并执行完成 */
    EXECUTED,
    /** 审批驳回，流程终止 */
    REJECTED,
    /** 要求修改，退回发起人 */
    CHANGES_REQUESTED;

    private static final Map<RunStage, Set<RunStage>> ALLOWED = new EnumMap<>(RunStage.class);

    static {
        ALLOWED.put(SUSPENDED, EnumSet.of(APPROVED, REJECTED, CHANGES_REQUESTED));
        ALLOWED.put(APPROVED, EnumSet.of(EXECUTED));
        ALLOWED.put(CHANGES_REQUESTED, EnumSet.of(SUSPENDED));
        ALLOWED.put(EXECUTED, EnumSet.noneOf(RunStage.class));
        ALLOWED.put(REJECTED, EnumSet.noneOf(RunStage.class));
    }

    public boolean canTransitionTo(RunStage next) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(next);
    }

    public Set<RunStage> allowedNext() {
        return ALLOWED.getOrDefault(this, Set.of());
    }

    public boolean isTerminal() {
        return this == EXECUTED || this == REJECTED;
    }

    public RunStage requireTransitionTo(RunStage next) {
        if (!canTransitionTo(next)) {
            throw new IllegalStateException(
                    "非法流转: " + this + " -> " + next + "，允许: " + allowedNext());
        }
        return next;
    }
}
