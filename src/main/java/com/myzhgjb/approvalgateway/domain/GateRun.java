package com.myzhgjb.approvalgateway.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 被门禁挂起的 run。
 *
 * <p>它只做一件事：记住自己停在哪个阶段，以及是哪条审批把它拦下的。
 * 审批通过后从 APPROVED 走到 EXECUTED，驳回则终止。</p>
 */
public class GateRun {

    private final String runId;
    private final String action;
    private final long amountCents;
    private final String applicant;
    private final String summary;
    private int checkpointSeq;
    private String approvalId;
    private RunStage stage;
    private final List<Map<String, Object>> history = new ArrayList<>();

    public GateRun(String runId, String action, long amountCents, String applicant, String summary) {
        this.runId = runId;
        this.action = action;
        this.amountCents = amountCents;
        this.applicant = applicant;
        this.summary = summary;
        this.stage = RunStage.SUSPENDED;
    }

    public void moveTo(RunStage next) {
        this.stage = this.stage.requireTransitionTo(next);
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("stage", next.name());
        h.put("at", java.time.Instant.now().toString());
        history.add(h);
    }

    public Map<String, Object> toView() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", runId);
        m.put("action", action);
        m.put("amountCents", amountCents);
        m.put("amountYuan", String.format("%.2f", amountCents / 100.0));
        m.put("applicant", applicant);
        m.put("summary", summary);
        m.put("checkpointSeq", checkpointSeq);
        m.put("approvalId", approvalId);
        m.put("stage", stage.name());
        m.put("history", history);
        return m;
    }

    public String getRunId() {
        return runId;
    }

    public String getAction() {
        return action;
    }

    public long getAmountCents() {
        return amountCents;
    }

    public String getApplicant() {
        return applicant;
    }

    public String getSummary() {
        return summary;
    }

    public int getCheckpointSeq() {
        return checkpointSeq;
    }

    public void setCheckpointSeq(int checkpointSeq) {
        this.checkpointSeq = checkpointSeq;
    }

    public String getApprovalId() {
        return approvalId;
    }

    public void setApprovalId(String approvalId) {
        this.approvalId = approvalId;
    }

    public RunStage getStage() {
        return stage;
    }

    public void setStage(RunStage stage) {
        this.stage = stage;
    }
}
