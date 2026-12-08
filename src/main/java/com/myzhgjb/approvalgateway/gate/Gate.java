package com.myzhgjb.approvalgateway.gate;

import com.myzhgjb.approvalgateway.audit.AuditTrail;
import com.myzhgjb.approvalgateway.domain.ApprovalRequest;
import com.myzhgjb.approvalgateway.domain.Decision;
import com.myzhgjb.approvalgateway.domain.GateRun;
import com.myzhgjb.approvalgateway.domain.RunStage;
import com.myzhgjb.approvalgateway.policy.ActionType;
import com.myzhgjb.approvalgateway.policy.ApprovalPolicy;
import com.myzhgjb.approvalgateway.queue.PendingQueue;
import com.myzhgjb.approvalgateway.token.ResumeToken;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 审批门禁：Agent 在敏感动作前必须在这里停下来。
 *
 * <pre>
 * suspend()  → 生成 ApprovalRequest（PENDING）+ ResumeToken，run 置 SUSPENDED
 * decide()   → APPROVE / REJECT / REQUEST_CHANGES，三态各自推 run 走不同分支
 * resume()   → 用令牌校验 runId + checkpointSeq，通过才允许继续执行
 * </pre>
 */
@Service
public class Gate {

    private final PendingQueue queue;
    private final AuditTrail audit;
    private final ApprovalPolicy policy;
    private final Map<String, GateRun> runs = new ConcurrentHashMap<>();
    private final AtomicInteger checkpointGen = new AtomicInteger(4);
    private final AtomicInteger tokenRejected = new AtomicInteger();
    private final AtomicInteger autoPassed = new AtomicInteger();
    private final AtomicInteger runGen = new AtomicInteger(700);

    public Gate(PendingQueue queue, AuditTrail audit, ApprovalPolicy policy) {
        this.queue = queue;
        this.audit = audit;
        this.policy = policy;
    }

    /** 重启后把挂起中的 run 从队列里重建回内存 */
    @PostConstruct
    public void boot() {
        rebuildRuns();
        seedIfEmpty();
    }

    private void rebuildRuns() {
        for (ApprovalRequest r : queue.listPending()) {
            if (!runs.containsKey(r.getRunId())) {
                runs.put(r.getRunId(), runOf(r, RunStage.SUSPENDED));
            }
        }
    }

    private GateRun runOf(ApprovalRequest r, RunStage stage) {
        GateRun run = new GateRun(r.getRunId(), r.getAction(), r.getAmountCents(), r.getApplicant(), r.getSummary());
        run.setApprovalId(r.getId());
        run.setCheckpointSeq(r.getCheckpointSeq());
        run.setStage(stage);
        return run;
    }

    // ---------------------------------------------------------------- 挂起

    public Map<String, Object> suspend(String actionRaw, String amountYuan, String applicant,
                                       String summary, long backdateMinutes) {
        ActionType action = ActionType.of(actionRaw);
        long amountCents = parseYuan(amountYuan);
        ApprovalPolicy.PolicyDecision pd = policy.evaluate(action, amountCents);

        if (!pd.approvalRequired()) {
            autoPassed.incrementAndGet();
            audit.record("system", "auto_pass", action.name(),
                    "金额 " + amountYuan + " 元低于阈值，自动放行", "auto_passed");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("suspended", false);
            m.put("policy", pd);
            m.put("message", pd.reason());
            return m;
        }

        String runId = "RUN-" + runGen.incrementAndGet();
        int seq = checkpointGen.addAndGet(2);
        Instant createdAt = Instant.now().minus(backdateMinutes, ChronoUnit.MINUTES);

        ApprovalRequest req = queue.create(runId, action.name(), action.getLabel(),
                summary == null || summary.isBlank() ? action.getLabel() + " · " + amountYuan + " 元" : summary,
                amountCents, applicant == null ? "未知申请人" : applicant, action.getRequiredRole(),
                seq, null, createdAt);
        String token = ResumeToken.issue(runId, seq, req.getId());
        queue.attachToken(req.getId(), token);

        GateRun run = new GateRun(runId, action.name(), amountCents, req.getApplicant(), req.getSummary());
        run.setApprovalId(req.getId());
        run.setCheckpointSeq(seq);
        runs.put(runId, run);

        audit.record("agent", "suspend", req.getId(),
                "动作 " + action.getLabel() + " 金额 " + amountYuan + " 元，挂起等待 " + action.getRequiredRole(),
                "pending");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("suspended", true);
        m.put("request", req.toView());
        m.put("run", run.toView());
        m.put("policy", pd);
        m.put("message", "已挂起，等待 " + action.getRequiredRole() + " 审批");
        return m;
    }

    // ---------------------------------------------------------------- 决策

    public Map<String, Object> decide(String approvalId, String decisionRaw, String operator, String comment) {
        Decision decision = Decision.of(decisionRaw);
        ApprovalRequest req = queue.get(approvalId);
        if (!req.isPending()) {
            throw new IllegalStateException("该审批已处理（" + req.getStatus() + "），不能重复决策");
        }
        String op = operator == null || operator.isBlank() ? req.getRequiredRole() : operator;
        queue.decide(approvalId, decision, op, comment);

        GateRun run = runs.computeIfAbsent(req.getRunId(), k -> runOf(req, RunStage.SUSPENDED));
        switch (decision) {
            case APPROVE -> {
                run.moveTo(RunStage.APPROVED);
                run.moveTo(RunStage.EXECUTED);
            }
            case REJECT -> run.moveTo(RunStage.REJECTED);
            case REQUEST_CHANGES -> run.moveTo(RunStage.CHANGES_REQUESTED);
        }

        audit.record(op, "decide_" + decision.name().toLowerCase(), approvalId,
                "对 " + req.getActionLabel() + "（" + req.getRunId() + "）执行 " + decision.getLabel()
                        + (comment == null || comment.isBlank() ? "" : "，意见：" + comment),
                req.getStatus());

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("request", queue.get(approvalId).toView());
        m.put("run", run.toView());
        m.put("resumeToken", req.getResumeToken());
        m.put("message", "决策已记录：" + decision.getLabel());
        return m;
    }

    // ---------------------------------------------------------------- 恢复

    /** 用令牌恢复：令牌必须属于这个 run，且检查点序号一致 */
    public Map<String, Object> resume(String runId, String token, int checkpointSeq) {
        ResumeToken.Check check = ResumeToken.validate(token, runId, checkpointSeq);
        if (!check.valid()) {
            tokenRejected.incrementAndGet();
            audit.record("system", "resume_rejected", runId, check.reason(), "rejected");
            throw new IllegalStateException("恢复被拒绝：" + check.reason());
        }
        GateRun run = runs.get(runId);
        if (run == null) {
            throw new IllegalArgumentException("找不到该 run: " + runId);
        }
        if (run.getStage() != RunStage.APPROVED && run.getStage() != RunStage.EXECUTED) {
            throw new IllegalStateException("run 当前阶段为 " + run.getStage() + "，不允许恢复执行");
        }
        if (run.getStage() == RunStage.APPROVED) {
            run.moveTo(RunStage.EXECUTED);
        }
        audit.record("system", "resume", runId,
                "令牌校验通过（runId + 检查点 #" + checkpointSeq + "），继续执行", "executed");

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run", run.toView());
        m.put("tokenCheck", Map.of("valid", true, "reason", check.reason()));
        m.put("message", "已恢复执行");
        return m;
    }

    /** 只校验令牌，不执行，用于演示跨单恢复被拒 */
    public Map<String, Object> verifyToken(String approvalId, String runId, int checkpointSeq) {
        ApprovalRequest req = queue.get(approvalId);
        ResumeToken.Check check = ResumeToken.validate(req.getResumeToken(), runId, checkpointSeq);
        if (!check.valid()) {
            tokenRejected.incrementAndGet();
            audit.record("system", "token_check_failed", approvalId, check.reason(), "rejected");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("valid", check.valid());
        m.put("reason", check.reason());
        m.put("tokenRunId", check.tokenRunId());
        m.put("tokenSeq", check.tokenSeq());
        m.put("requestedRunId", runId);
        m.put("requestedSeq", checkpointSeq);
        return m;
    }

    // ---------------------------------------------------------------- 运维动作

    public Map<String, Object> scanEscalation() {
        List<ApprovalRequest> escalated = queue.scanEscalation();
        for (ApprovalRequest r : escalated) {
            audit.record("system", "escalate", r.getId(),
                    "等待超过 " + queue.escalateAfter().toMinutes() + " 分钟，标记升级（不自动放行）",
                    "escalated");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("newlyEscalated", escalated.size());
        m.put("ids", escalated.stream().map(ApprovalRequest::getId).toList());
        m.put("escalateMinutes", queue.escalateAfter().toMinutes());
        return m;
    }

    public Map<String, Object> remind(String approvalId) {
        boolean sent = queue.remindOnce(approvalId);
        ApprovalRequest req = queue.get(approvalId);
        if (sent) {
            audit.record("system", "remind", approvalId,
                    "已向 " + req.getRequiredRole() + " 催办一次", "reminded");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sent", sent);
        m.put("remindCount", req.getRemindCount());
        m.put("message", sent ? "已催办一次" : "本单已催办过，不会重复打扰");
        return m;
    }

    // ---------------------------------------------------------------- 查询

    public Map<String, Object> detail(String approvalId) {
        ApprovalRequest req = queue.get(approvalId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("request", req.toView());
        GateRun run = runs.get(req.getRunId());
        m.put("run", run == null ? null : run.toView());
        m.put("stage", run == null ? "UNKNOWN" : run.getStage().name());
        m.put("allowedStages", run == null ? List.of() : run.getStage().allowedNext());
        return m;
    }

    public List<Map<String, Object>> pending() {
        List<Map<String, Object>> list = new ArrayList<>(queue.viewPending());
        list.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("createdAt")));
        return list;
    }

    public Map<String, Object> history() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("decided", queue.viewDecided());
        m.put("audit", audit.list());
        return m;
    }

    public Map<String, Object> dashboard() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pendingCount", queue.pendingCount());
        m.put("approvedToday", queue.approvedToday());
        m.put("decidedToday", queue.decidedToday());
        m.put("escalatedCount", queue.listPending().stream()
                .filter(r -> r.isEscalated() || queue.needsEscalation(r)).count());
        m.put("avgHandleSeconds", queue.avgHandleSeconds());
        m.put("avgHandleText", human(queue.avgHandleSeconds()));
        m.put("tokenRejected", tokenRejected.get());
        m.put("autoPassed", autoPassed.get());
        m.put("totalRequests", queue.size());
        m.put("escalateMinutes", queue.escalateAfter().toMinutes());
        m.put("auditSize", audit.size());
        m.put("runsInMemory", runs.size());
        return m;
    }

    public void reset() {
        queue.clear();
        audit.clear();
        runs.clear();
        tokenRejected.set(0);
        autoPassed.set(0);
        checkpointGen.set(4);
        seedIfEmpty();
    }

    // ---------------------------------------------------------------- 演示数据

    /** 首次启动灌演示数据（1 超时升级 / 2 待处理 / 1 已批 / 1 要求修改） */
    public void seedIfEmpty() {
        if (queue.size() > 0) {
            return;
        }
        // 1) 大额采购，等了 48 分钟 → 已升级
        suspend("CREATE_PURCHASE_ORDER", "128000.00", "张伟",
                "向鼎信供应链采购连接器 5000 件", 48);
        // 2) 退款，12 分钟
        suspend("REFUND", "8600.00", "李娜", "客户退货退款 · 订单 SO-2026-1183", 12);
        // 3) 数据导出，3 分钟
        suspend("BULK_EXPORT", "0.00", "王强", "导出华东区客户清单用于季度复盘", 3);
        // 4) 已批准的一条（历史）
        Map<String, Object> approved = suspend("CREATE_PURCHASE_ORDER", "5800.00", "陈静",
                "补货：包装耗材 200 件", 120);
        String approvedId = idOf(approved);
        queue.decide(approvedId, Decision.APPROVE, "采购经理 周全", "金额小、供应商稳定，同意",
                Instant.now().minus(95, ChronoUnit.MINUTES));
        audit.record("采购经理 周全", "decide_approve", approvedId,
                "补货：包装耗材 200 件 · 同意", "APPROVED");
        markRun(approvedId, RunStage.APPROVED, RunStage.EXECUTED);
        // 5) 要求修改的一条（历史）
        Map<String, Object> changes = suspend("REFUND", "1800.00", "赵敏",
                "运费补偿退款", 60);
        String changesId = idOf(changes);
        queue.decide(changesId, Decision.REQUEST_CHANGES, "财务主管 何静", "请补充运费凭证后再提交",
                Instant.now().minus(40, ChronoUnit.MINUTES));
        audit.record("财务主管 何静", "decide_request_changes", changesId,
                "运费补偿退款 · 要求补充凭证", "CHANGES_REQUESTED");
        markRun(changesId, RunStage.CHANGES_REQUESTED);

        // 及时标记一遍超时
        for (ApprovalRequest r : queue.scanEscalation()) {
            audit.record("system", "escalate", r.getId(),
                    "等待超过 " + queue.escalateAfter().toMinutes() + " 分钟，标记升级", "escalated");
        }
    }

    /** 演示数据里直接改队列后，把对应 run 的阶段一并对齐 */
    private void markRun(String approvalId, RunStage... stages) {
        for (GateRun run : runs.values()) {
            if (approvalId.equals(run.getApprovalId())) {
                for (RunStage s : stages) {
                    run.moveTo(s);
                }
                return;
            }
        }
    }

    private static String idOf(Map<String, Object> result) {
        Object req = result.get("request");
        if (req instanceof Map<?, ?> m) {
            return String.valueOf(m.get("id"));
        }
        throw new IllegalStateException("演示数据创建失败：该金额可能低于阈值被自动放行，请调高示例金额");
    }

    static long parseYuan(String amountYuan) {
        if (amountYuan == null || amountYuan.isBlank()) {
            return 0L;
        }
        try {
            return new BigDecimal(amountYuan.trim()).movePointRight(2).longValueExact();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("金额格式不合法: " + amountYuan);
        }
    }

    private static String human(long seconds) {
        if (seconds < 60) {
            return seconds + " 秒";
        }
        if (seconds < 3600) {
            return (seconds / 60) + " 分钟";
        }
        return String.format("%.1f 小时", seconds / 3600.0);
    }
}
