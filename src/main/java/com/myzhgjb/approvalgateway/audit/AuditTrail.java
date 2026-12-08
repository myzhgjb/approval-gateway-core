package com.myzhgjb.approvalgateway.audit;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 审计日志：谁、什么时候、对哪条审批、做了什么、结果如何。
 *
 * <p>审批是"人做的决定"，比机器动作更需要留痕：出问题时第一个要回答的是
 * "谁批准的、依据是什么"。所以每条决策、催办、升级、令牌拒绝都落盘。</p>
 */
@Component
public class AuditTrail {

    private final Path file;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();

    public AuditTrail(@Value("${agent.data-dir:./data}") String dataDir) {
        this.file = Path.of(dataDir, "approvals", "audit.json");
    }

    @PostConstruct
    public void load() {
        try {
            Files.createDirectories(file.getParent());
            if (!Files.exists(file)) {
                return;
            }
            List<Map<String, Object>> loaded = mapper.readValue(file.toFile(),
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            events.addAll(loaded);
        } catch (IOException e) {
            System.err.println("[审计] 历史加载失败: " + e.getMessage());
        }
    }

    public Map<String, Object> record(String actor, String action, String target, String detail, String result) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", UUID.randomUUID().toString().substring(0, 8));
        e.put("at", Instant.now().toString());
        e.put("actor", actor);
        e.put("action", action);
        e.put("target", target);
        e.put("detail", detail);
        e.put("result", result);
        events.add(e);
        persist();
        return e;
    }

    /** 最新在前 */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> copy = new ArrayList<>(events);
        java.util.Collections.reverse(copy);
        return copy;
    }

    public int size() {
        return events.size();
    }

    public void clear() {
        events.clear();
        synchronized (lock) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                throw new IllegalStateException("清空审计失败", e);
            }
        }
    }

    private void persist() {
        synchronized (lock) {
            try {
                Files.createDirectories(file.getParent());
                mapper.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), events);
            } catch (IOException e) {
                throw new IllegalStateException("审计写入失败", e);
            }
        }
    }
}
