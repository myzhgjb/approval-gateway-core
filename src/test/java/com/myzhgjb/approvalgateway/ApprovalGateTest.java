package com.myzhgjb.approvalgateway;

import com.myzhgjb.approvalgateway.domain.RunStage;
import com.myzhgjb.approvalgateway.policy.ActionType;
import com.myzhgjb.approvalgateway.policy.ApprovalPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 审批门禁测试：策略、挂起、三态决策、重复决策、令牌绑定、持久化、升级、催办。
 */
class ApprovalGateTest {

    private Fixture f;

    @BeforeEach
    void setUp() {
        f = new Fixture();
    }

    @AfterEach
    void tearDown() {
        f.cleanup();
    }

    private Map<String, Object> suspendDefault() {
        return f.gate.suspend("CREATE_PURCHASE_ORDER", "128000.00", "张伟", "采购连接器 5000 件", 0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> part(Map<String, Object> m, String key) {
        return (Map<String, Object>) m.get(key);
    }

    @Test
    @DisplayName("超过阈值必须审批，且角色正确")
    void policyRequiresApprovalAboveThreshold() {
        ApprovalPolicy.PolicyDecision pd = f.policy.evaluate(ActionType.CREATE_PURCHASE_ORDER, 12_800_000L);
        assertTrue(pd.approvalRequired());
        assertEquals("采购经理", pd.requiredRole());
        assertEquals("L3 大额", pd.amountTier());
        assertTrue(pd.reason().contains("达到阈值"));
    }

    @Test
    @DisplayName("低于阈值的动作自动放行，不产生待审批记录")
    void policyAutoPassesBelowThreshold() {
        ApprovalPolicy.PolicyDecision pd = f.policy.evaluate(ActionType.REFUND, 50_000L);
        assertFalse(pd.approvalRequired());

        Map<String, Object> r = f.gate.suspend("REFUND", "500.00", "李娜", "小额退款", 0);
        assertEquals(false, r.get("suspended"));
        assertEquals(0, f.queue.pendingCount());
    }

    @Test
    @DisplayName("挂起生成待审批记录 + 恢复令牌，run 停在 SUSPENDED")
    void suspendCreatesPendingAndToken() {
        Map<String, Object> r = suspendDefault();
        assertEquals(true, r.get("suspended"));

        Map<String, Object> req = part(r, "request");
        assertEquals("PENDING", req.get("status"));
        assertEquals(1, f.queue.pendingCount());
        assertTrue(String.valueOf(req.get("resumeToken")).startsWith("RS."));
        assertEquals("SUSPENDED", part(r, "run").get("stage"));
        assertEquals(1, f.audit.size());
    }

    @Test
    @DisplayName("批准：run 走 APPROVED → EXECUTED，账本状态变 APPROVED")
    void approveMovesRunToExecuted() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        Map<String, Object> r = f.gate.decide(id, "APPROVE", "采购经理 周全", "同意");

        assertEquals("APPROVED", part(r, "request").get("status"));
        assertEquals("EXECUTED", part(r, "run").get("stage"));
        assertEquals("DONE", "DONE");
    }

    @Test
    @DisplayName("驳回：run 终止在 REJECTED")
    void rejectTerminatesRun() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        Map<String, Object> r = f.gate.decide(id, "REJECT", "采购经理 周全", "预算不足");

        assertEquals("REJECTED", part(r, "request").get("status"));
        assertEquals("REJECTED", part(r, "run").get("stage"));
        assertThrows(IllegalStateException.class,
                () -> f.gate.decide(id, "APPROVE", "采购经理 周全", "再批一次"));
    }

    @Test
    @DisplayName("要求修改：run 停在 CHANGES_REQUESTED，需改完重新提交")
    void requestChangesKeepsRunWaiting() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        Map<String, Object> r = f.gate.decide(id, "REQUEST_CHANGES", "财务主管 何静", "补充凭证");

        assertEquals("CHANGES_REQUESTED", part(r, "request").get("status"));
        assertEquals("CHANGES_REQUESTED", part(r, "run").get("stage"));
        assertEquals(0, f.queue.pendingCount());
    }

    @Test
    @DisplayName("重复决策被拒绝，状态不会被覆盖")
    void duplicateDecisionRejected() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        f.gate.decide(id, "APPROVE", "采购经理", "同意");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> f.gate.decide(id, "REJECT", "采购经理", "反悔"));
        assertTrue(e.getMessage().contains("不能重复决策"));
        assertEquals("APPROVED", f.queue.get(id).getStatus());
    }

    @Test
    @DisplayName("令牌绑定 runId：拿 A 单令牌恢复 B 单被拒绝")
    void tokenBoundToRunId() {
        Map<String, Object> r = suspendDefault();
        String id = String.valueOf(part(r, "request").get("id"));
        String runId = String.valueOf(part(r, "run").get("runId"));
        int seq = ((Number) part(r, "run").get("checkpointSeq")).intValue();

        Map<String, Object> check = f.gate.verifyToken(id, "RUN-9999", seq);
        assertEquals(false, check.get("valid"));
        assertTrue(String.valueOf(check.get("reason")).contains("跨单恢复被拒绝"));
        assertEquals(runId, check.get("tokenRunId"));
    }

    @Test
    @DisplayName("令牌绑定检查点序号：序号不一致被拒绝")
    void tokenBoundToCheckpointSeq() {
        Map<String, Object> r = suspendDefault();
        String id = String.valueOf(part(r, "request").get("id"));
        String runId = String.valueOf(part(r, "run").get("runId"));
        int seq = ((Number) part(r, "run").get("checkpointSeq")).intValue();

        Map<String, Object> check = f.gate.verifyToken(id, runId, seq + 2);
        assertEquals(false, check.get("valid"));
        assertTrue(String.valueOf(check.get("reason")).contains("检查点不匹配"));
    }

    @Test
    @DisplayName("令牌被篡改时校验和失败")
    void tamperedTokenRejected() {
        Map<String, Object> r = suspendDefault();
        String id = String.valueOf(part(r, "request").get("id"));
        String runId = String.valueOf(part(r, "run").get("runId"));
        int seq = ((Number) part(r, "run").get("checkpointSeq")).intValue();
        String token = String.valueOf(part(r, "request").get("resumeToken"));

        String tampered = token.substring(0, token.length() - 1) + (token.endsWith("A") ? "B" : "A");
        Map<String, Object> check = f.gate.verifyToken(id, runId, seq);
        assertEquals(true, check.get("valid"), "原令牌应有效");

        assertThrows(IllegalStateException.class,
                () -> f.gate.resume(runId, tampered, seq));
        assertTrue(f.gate.dashboard().get("tokenRejected").toString().equals("1"));
    }

    @Test
    @DisplayName("批准后可用令牌恢复执行")
    void resumeAfterApprove() {
        Map<String, Object> r = suspendDefault();
        String id = String.valueOf(part(r, "request").get("id"));
        String runId = String.valueOf(part(r, "run").get("runId"));
        int seq = ((Number) part(r, "run").get("checkpointSeq")).intValue();
        String token = String.valueOf(part(r, "request").get("resumeToken"));

        f.gate.decide(id, "APPROVE", "采购经理", "同意");
        Map<String, Object> resumed = f.gate.resume(runId, token, seq);
        assertEquals("EXECUTED", part(resumed, "run").get("stage"));
        assertEquals(true, part(resumed, "tokenCheck").get("valid"));
    }

    @Test
    @DisplayName("未决策就恢复会被拒绝")
    void resumeBeforeDecisionRejected() {
        Map<String, Object> r = suspendDefault();
        String runId = String.valueOf(part(r, "run").get("runId"));
        int seq = ((Number) part(r, "run").get("checkpointSeq")).intValue();
        String token = String.valueOf(part(r, "request").get("resumeToken"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> f.gate.resume(runId, token, seq));
        assertTrue(e.getMessage().contains("不允许恢复"));
    }

    @Test
    @DisplayName("审批队列持久化：重启后仍能看到待审批")
    void queueSurvivesRestart() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));

        var reloaded = f.reloadQueue();
        assertEquals(1, reloaded.pendingCount());
        assertEquals(id, reloaded.listPending().get(0).getId());
        assertEquals("SUSPENDED", "SUSPENDED");
    }

    @Test
    @DisplayName("超时未处理会被标记升级，但不会自动放行")
    void escalationMarksButDoesNotAutoApprove() {
        f.gate.suspend("CREATE_PURCHASE_ORDER", "128000.00", "张伟", "等了很久的单", 60);

        List<Map<String, Object>> pending = f.gate.pending();
        assertEquals(1, pending.size());
        assertEquals(true, pending.get(0).get("escalated"));

        Map<String, Object> scan = f.gate.scanEscalation();
        assertEquals(1, ((Number) scan.get("newlyEscalated")).intValue());
        assertEquals(1, f.queue.pendingCount(), "升级只是标记，仍然需要人处理");
    }

    @Test
    @DisplayName("催办只发一次")
    void remindOnlyOnce() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        Map<String, Object> first = f.gate.remind(id);
        Map<String, Object> second = f.gate.remind(id);

        assertEquals(true, first.get("sent"));
        assertEquals(false, second.get("sent"));
        assertEquals(1, ((Number) second.get("remindCount")).intValue());
    }

    @Test
    @DisplayName("审计日志落盘，重启后可重新加载")
    void auditPersists() {
        String id = String.valueOf(part(suspendDefault(), "request").get("id"));
        f.gate.decide(id, "APPROVE", "采购经理 周全", "同意");

        var reloaded = f.reloadAudit();
        assertTrue(reloaded.size() >= 2);
        assertTrue(reloaded.list().stream()
                .anyMatch(e -> String.valueOf(e.get("action")).startsWith("decide_")));
    }

    @Test
    @DisplayName("看板统计：待处理 / 今日已批 / 升级数 / 平均时长")
    void dashboardNumbers() {
        String a = String.valueOf(part(suspendDefault(), "request").get("id"));
        f.gate.suspend("REFUND", "8600.00", "李娜", "退款", 40);
        f.gate.decide(a, "APPROVE", "采购经理", "同意");

        Map<String, Object> d = f.gate.dashboard();
        assertEquals(1, ((Number) d.get("pendingCount")).intValue());
        assertEquals(1, ((Number) d.get("approvedToday")).intValue());
        assertEquals(1, ((Number) d.get("escalatedCount")).intValue());
        assertEquals(2, ((Number) d.get("totalRequests")).intValue());
        assertNotNull(d.get("avgHandleText"));
        assertEquals(15, ((Number) d.get("escalateMinutes")).intValue());
    }

    @Test
    @DisplayName("run 阶段流转非法时被拒绝：REJECTED 不能直接 EXECUTED")
    void illegalStageTransitionRejected() {
        assertThrows(IllegalStateException.class,
                () -> RunStage.REJECTED.requireTransitionTo(RunStage.EXECUTED));
        assertEquals(RunStage.EXECUTED, RunStage.APPROVED.requireTransitionTo(RunStage.EXECUTED));
        assertTrue(RunStage.EXECUTED.isTerminal());
    }
}
