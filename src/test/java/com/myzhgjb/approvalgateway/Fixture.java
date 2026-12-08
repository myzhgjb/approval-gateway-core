package com.myzhgjb.approvalgateway;

import com.myzhgjb.approvalgateway.audit.AuditTrail;
import com.myzhgjb.approvalgateway.gate.Gate;
import com.myzhgjb.approvalgateway.policy.ApprovalPolicy;
import com.myzhgjb.approvalgateway.queue.PendingQueue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

/**
 * 测试夹具：手工装配，不启动 Spring 容器，也不灌演示数据。
 */
public class Fixture {

    public final String dataDir;
    public final PendingQueue queue;
    public final AuditTrail audit;
    public final ApprovalPolicy policy;
    public final Gate gate;

    public Fixture() {
        this.dataDir = "target/test-data/" + UUID.randomUUID();
        this.queue = new PendingQueue(dataDir, 15);
        this.audit = new AuditTrail(dataDir);
        this.policy = new ApprovalPolicy();
        this.gate = new Gate(queue, audit, policy);
    }

    /** 模拟进程重启：同一数据目录重新装配 */
    public PendingQueue reloadQueue() {
        PendingQueue fresh = new PendingQueue(dataDir, 15);
        fresh.load();
        return fresh;
    }

    public AuditTrail reloadAudit() {
        AuditTrail fresh = new AuditTrail(dataDir);
        fresh.load();
        return fresh;
    }

    public void cleanup() {
        try {
            Path path = Path.of(dataDir);
            if (Files.exists(path)) {
                try (var walk = Files.walk(path)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignore) {
                        }
                    });
                }
            }
        } catch (Exception ignore) {
        }
    }
}
