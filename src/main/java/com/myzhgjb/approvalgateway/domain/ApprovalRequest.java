package com.myzhgjb.approvalgateway.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条待审批事项（也是队列里持久化的那条记录）。
 *
 * <p>字段刻意冗余：动作名、金额、申请人、runId、checkpointSeq 全部存下来。
 * 因为审批人打开的是队列，不是原始业务单据；如果这里只存 id，
 * 重启后或跨服务时就得回查业务库，队列反而不独立。</p>
 */
public class ApprovalRequest {

    public static final String PENDING = "PENDING";

    private String id;
    private String runId;
    private String action;
    private String actionLabel;
    private String summary;
    private long amountCents;
    private String applicant;
    private String requiredRole;
    private int checkpointSeq;
    private String status;
    private String resumeToken;
    private String createdAt;
    private String decidedAt;
    private String operator;
    private String comment;
    private boolean escalated;
    private int remindCount;

    public ApprovalRequest() {
    }

    public ApprovalRequest(String id, String runId, String action, String actionLabel, String summary,
                           long amountCents, String applicant, String requiredRole,
                           int checkpointSeq, String resumeToken, Instant createdAt) {
        this.id = id;
        this.runId = runId;
        this.action = action;
        this.actionLabel = actionLabel;
        this.summary = summary;
        this.amountCents = amountCents;
        this.applicant = applicant;
        this.requiredRole = requiredRole;
        this.checkpointSeq = checkpointSeq;
        this.resumeToken = resumeToken;
        this.status = PENDING;
        this.createdAt = createdAt.toString();
    }

    public boolean isPending() {
        return PENDING.equals(status);
    }

    public long waitSeconds() {
        Instant start = Instant.parse(createdAt);
        Instant end = decidedAt == null ? Instant.now() : Instant.parse(decidedAt);
        return Math.max(0, Duration.between(start, end).getSeconds());
    }

    public String waitText() {
        long s = waitSeconds();
        if (s < 60) {
            return s + " 秒";
        }
        if (s < 3600) {
            return (s / 60) + " 分钟";
        }
        return (s / 3600) + " 小时 " + ((s % 3600) / 60) + " 分";
    }

    public Map<String, Object> toView() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("runId", runId);
        m.put("action", action);
        m.put("actionLabel", actionLabel);
        m.put("summary", summary);
        m.put("amountCents", amountCents);
        m.put("amountYuan", String.format("%.2f", amountCents / 100.0));
        m.put("applicant", applicant);
        m.put("requiredRole", requiredRole);
        m.put("checkpointSeq", checkpointSeq);
        m.put("status", status);
        m.put("createdAt", createdAt);
        m.put("decidedAt", decidedAt);
        m.put("operator", operator);
        m.put("comment", comment);
        m.put("escalated", escalated);
        m.put("remindCount", remindCount);
        m.put("waitSeconds", waitSeconds());
        m.put("waitText", waitText());
        m.put("resumeToken", resumeToken);
        return m;
    }

    public static ApprovalRequest fromView(Map<String, Object> m) {
        ApprovalRequest r = new ApprovalRequest();
        r.id = str(m.get("id"));
        r.runId = str(m.get("runId"));
        r.action = str(m.get("action"));
        r.actionLabel = str(m.get("actionLabel"));
        r.summary = str(m.get("summary"));
        r.amountCents = m.get("amountCents") == null ? 0L : ((Number) m.get("amountCents")).longValue();
        r.applicant = str(m.get("applicant"));
        r.requiredRole = str(m.get("requiredRole"));
        r.checkpointSeq = m.get("checkpointSeq") == null ? 0 : ((Number) m.get("checkpointSeq")).intValue();
        r.status = str(m.get("status"));
        r.resumeToken = str(m.get("resumeToken"));
        r.createdAt = str(m.get("createdAt"));
        r.decidedAt = str(m.get("decidedAt"));
        r.operator = str(m.get("operator"));
        r.comment = str(m.get("comment"));
        r.escalated = Boolean.TRUE.equals(m.get("escalated"));
        r.remindCount = m.get("remindCount") == null ? 0 : ((Number) m.get("remindCount")).intValue();
        return r;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    // --- getters / setters ---

    public String getId() {
        return id;
    }

    public String getRunId() {
        return runId;
    }

    public String getAction() {
        return action;
    }

    public String getActionLabel() {
        return actionLabel;
    }

    public String getSummary() {
        return summary;
    }

    public long getAmountCents() {
        return amountCents;
    }

    public String getApplicant() {
        return applicant;
    }

    public String getRequiredRole() {
        return requiredRole;
    }

    public int getCheckpointSeq() {
        return checkpointSeq;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getResumeToken() {
        return resumeToken;
    }

    public void setResumeToken(String resumeToken) {
        this.resumeToken = resumeToken;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public String getDecidedAt() {
        return decidedAt;
    }

    public void setDecidedAt(String decidedAt) {
        this.decidedAt = decidedAt;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public boolean isEscalated() {
        return escalated;
    }

    public void setEscalated(boolean escalated) {
        this.escalated = escalated;
    }

    public int getRemindCount() {
        return remindCount;
    }

    public void setRemindCount(int remindCount) {
        this.remindCount = remindCount;
    }
}
