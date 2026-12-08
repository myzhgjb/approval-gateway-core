package com.myzhgjb.approvalgateway.queue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myzhgjb.approvalgateway.domain.ApprovalRequest;
import com.myzhgjb.approvalgateway.domain.Decision;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待审批队列：必须持久化。
 *
 * <p>如果队列只在内存里，服务一重启，检查点仍显示"待审批"，但审批记录已经没了——
 * 这张单既不能批也不能驳，只能人工修数据。这是长任务里最常见的"卡死"事故。</p>
 *
 * <p>队列同时负责：超时升级标记、催办去重、处理时长统计。</p>
 */
@Component
public class PendingQueue {

    private final Path storePath;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, ApprovalRequest> requests = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private final Duration escalateAfter;

    public PendingQueue(@Value("${agent.data-dir:./data}") String dataDir,
                        @Value("${agent.escalate-minutes:15}") long escalateMinutes) {
        this.storePath = Path.of(dataDir, "approvals", "queue.json");
        this.escalateAfter = Duration.ofMinutes(Math.max(1, escalateMinutes));
    }

    @PostConstruct
    public void load() {
        try {
            Files.createDirectories(storePath.getParent());
            if (!Files.exists(storePath)) {
                return;
            }
            List<Map<String, Object>> list = mapper.readValue(storePath.toFile(),
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            for (Map<String, Object> m : list) {
                ApprovalRequest r = ApprovalRequest.fromView(m);
                requests.put(r.getId(), r);
            }
        } catch (IOException e) {
            throw new IllegalStateException("审批队列加载失败: " + e.getMessage(), e);
        }
    }

    public ApprovalRequest create(String runId, String action, String actionLabel, String summary,
                                  long amountCents, String applicant, String requiredRole,
                                  int checkpointSeq, String resumeToken, Instant createdAt) {
        String id = "AP-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        ApprovalRequest req = new ApprovalRequest(id, runId, action, actionLabel, summary,
                amountCents, applicant, requiredRole, checkpointSeq, resumeToken,
                createdAt == null ? Instant.now() : createdAt);
        requests.put(id, req);
        persist();
        return req;
    }

    public ApprovalRequest get(String id) {
        ApprovalRequest r = requests.get(id);
        if (r == null) {
            throw new IllegalArgumentException("审批不存在: " + id);
        }
        return r;
    }

    /** 记录决策：已处理过的直接拒绝，不允许覆盖 */
    public ApprovalRequest decide(String id, Decision decision, String operator, String comment) {
        return decide(id, decision, operator, comment, Instant.now());
    }

    public ApprovalRequest decide(String id, Decision decision, String operator, String comment,
                                  Instant decidedAt) {
        ApprovalRequest r = get(id);
        if (!r.isPending()) {
            throw new IllegalStateException("该审批已处理（" + r.getStatus() + "），不能重复决策");
        }
        r.setStatus(decision.getResultStatus());
        r.setOperator(operator);
        r.setComment(comment);
        r.setDecidedAt(decidedAt.toString());
        persist();
        return r;
    }

    /** 挂上恢复令牌（令牌里绑定 runId + 检查点序号） */
    public ApprovalRequest attachToken(String id, String token) {
        ApprovalRequest r = get(id);
        r.setResumeToken(token);
        persist();
        return r;
    }

    public List<ApprovalRequest> listPending() {
        List<ApprovalRequest> list = new ArrayList<>();
        for (ApprovalRequest r : requests.values()) {
            if (r.isPending()) {
                list.add(r);
            }
        }
        list.sort(Comparator.comparing(ApprovalRequest::getCreatedAt));
        return list;
    }

    public List<ApprovalRequest> listDecided() {
        List<ApprovalRequest> list = new ArrayList<>();
        for (ApprovalRequest r : requests.values()) {
            if (!r.isPending()) {
                list.add(r);
            }
        }
        list.sort(Comparator.comparing((ApprovalRequest r) -> r.getDecidedAt() == null ? "" : r.getDecidedAt()).reversed());
        return list;
    }

    public boolean needsEscalation(ApprovalRequest r) {
        if (!r.isPending()) {
            return false;
        }
        return Duration.between(Instant.parse(r.getCreatedAt()), Instant.now()).compareTo(escalateAfter) > 0;
    }

    /** 扫描并把超时项标记为"已升级"（只标记，绝不自动放行） */
    public List<ApprovalRequest> scanEscalation() {
        List<ApprovalRequest> escalated = new ArrayList<>();
        for (ApprovalRequest r : listPending()) {
            if (needsEscalation(r) && !r.isEscalated()) {
                r.setEscalated(true);
                escalated.add(r);
            }
        }
        if (!escalated.isEmpty()) {
            persist();
        }
        return escalated;
    }

    /** 催办只发一次：第二次返回 false，避免把审批人骚扰到失联 */
    public boolean remindOnce(String id) {
        ApprovalRequest r = get(id);
        if (!r.isPending()) {
            throw new IllegalStateException("该审批已处理，无需催办");
        }
        if (r.getRemindCount() > 0) {
            return false;
        }
        r.setRemindCount(r.getRemindCount() + 1);
        persist();
        return true;
    }

    public long pendingCount() {
        return listPending().size();
    }

    public long escalatedCount() {
        return listPending().stream().filter(ApprovalRequest::isEscalated).count();
    }

    public long approvedToday() {
        LocalDate today = LocalDate.now();
        return requests.values().stream()
                .filter(r -> "APPROVED".equals(r.getStatus()) || "EXECUTED".equals(r.getStatus()))
                .filter(r -> withinToday(r.getDecidedAt(), today))
                .count();
    }

    public long decidedToday() {
        LocalDate today = LocalDate.now();
        return requests.values().stream()
                .filter(r -> !r.isPending())
                .filter(r -> withinToday(r.getDecidedAt(), today))
                .count();
    }

    private boolean withinToday(String iso, LocalDate today) {
        if (iso == null) {
            return false;
        }
        try {
            return Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate().equals(today);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 平均处理时长（秒），只统计已决策的 */
    public long avgHandleSeconds() {
        List<ApprovalRequest> decided = listDecided();
        if (decided.isEmpty()) {
            return 0;
        }
        long sum = 0;
        for (ApprovalRequest r : decided) {
            sum += Duration.between(Instant.parse(r.getCreatedAt()), Instant.parse(r.getDecidedAt())).getSeconds();
        }
        return Math.max(0, sum / decided.size());
    }

    public int size() {
        return requests.size();
    }

    public List<Map<String, Object>> viewPending() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ApprovalRequest r : listPending()) {
            Map<String, Object> v = new LinkedHashMap<>(r.toView());
            // 动态判定：没来得及点"扫描升级"也要在界面上把超时项标红
            v.put("escalated", r.isEscalated() || needsEscalation(r));
            list.add(v);
        }
        return list;
    }

    public List<Map<String, Object>> viewDecided() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ApprovalRequest r : listDecided()) {
            list.add(r.toView());
        }
        return list;
    }

    public void clear() {
        requests.clear();
        synchronized (writeLock) {
            try {
                Files.deleteIfExists(storePath);
            } catch (IOException e) {
                throw new IllegalStateException("清空审批队列失败", e);
            }
        }
    }

    private void persist() {
        synchronized (writeLock) {
            try {
                Files.createDirectories(storePath.getParent());
                List<Map<String, Object>> list = new ArrayList<>();
                for (ApprovalRequest r : requests.values()) {
                    list.add(r.toView());
                }
                mapper.writerWithDefaultPrettyPrinter().writeValue(storePath.toFile(), list);
            } catch (IOException e) {
                throw new IllegalStateException("审批队列持久化失败", e);
            }
        }
    }

    public Path getStorePath() {
        return storePath;
    }

    public Duration escalateAfter() {
        return escalateAfter;
    }
}
