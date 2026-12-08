package com.myzhgjb.approvalgateway.api;

import com.myzhgjb.approvalgateway.gate.Gate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审批工作台 REST 接口。
 */
@RestController
@RequestMapping("/api")
public class ApprovalController {

    private final Gate gate;

    public ApprovalController(Gate gate) {
        this.gate = gate;
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard() {
        return gate.dashboard();
    }

    @GetMapping("/approvals")
    public List<Map<String, Object>> approvals() {
        return gate.pending();
    }

    @GetMapping("/approvals/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        return gate.detail(id);
    }

    public record DecisionRequest(String decision, String operator, String comment) {
    }

    @PostMapping("/approvals/{id}/decide")
    public Map<String, Object> decide(@PathVariable String id,
                                      @RequestBody(required = false) DecisionRequest req) {
        String decision = req == null || req.decision() == null ? "APPROVE" : req.decision();
        String operator = req == null || req.operator() == null ? "审批经理" : req.operator();
        String comment = req == null ? null : req.comment();
        return gate.decide(id, decision, operator, comment);
    }

    @PostMapping("/approvals/{id}/remind")
    public Map<String, Object> remind(@PathVariable String id) {
        return gate.remind(id);
    }

    @PostMapping("/approvals/scan-escalation")
    public Map<String, Object> scan() {
        return gate.scanEscalation();
    }

    public record SuspendRequest(String action, String amountYuan, String applicant,
                                 String summary, Long backdateMinutes) {
    }

    @PostMapping("/requests")
    public Map<String, Object> create(@RequestBody(required = false) SuspendRequest req) {
        SuspendRequest r = req == null
                ? new SuspendRequest("CREATE_PURCHASE_ORDER", "128000.00", "张伟", null, 0L)
                : req;
        return gate.suspend(r.action(), r.amountYuan(), r.applicant(), r.summary(),
                r.backdateMinutes() == null ? 0L : r.backdateMinutes());
    }

    @GetMapping("/history")
    public Map<String, Object> history() {
        return gate.history();
    }

    public record TokenCheckRequest(String approvalId, String runId, Integer checkpointSeq) {
    }

    @PostMapping("/token/verify")
    public Map<String, Object> verify(@RequestBody TokenCheckRequest req) {
        if (req == null || req.approvalId() == null || req.runId() == null) {
            throw new IllegalArgumentException("approvalId 与 runId 必填");
        }
        return gate.verifyToken(req.approvalId(), req.runId(),
                req.checkpointSeq() == null ? 0 : req.checkpointSeq());
    }

    @PostMapping("/runs/{runId}/resume")
    public Map<String, Object> resume(@PathVariable String runId,
                                      @RequestParam String token,
                                      @RequestParam int seq) {
        return gate.resume(runId, token, seq);
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        gate.reset();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("message", "演示数据已重置");
        return m;
    }

    @ExceptionHandler
    public ResponseEntity<Map<String, Object>> handle(Exception e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getClass().getSimpleName());
        body.put("message", e.getMessage());
        return ResponseEntity.badRequest().body(body);
    }
}
