package com.myzhgjb.approvalgateway.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 恢复令牌：绑定 runId + checkpointSeq，防止"拿 A 单的批准去恢复 B 单"。
 *
 * <p>令牌是自包含的（payload 编码在令牌里 + 6 位校验和），
 * 因此服务重启后依然能校验，不依赖内存里的令牌表。</p>
 */
public final class ResumeToken {

    private ResumeToken() {
    }

    public record Check(boolean valid, String reason, String tokenRunId, int tokenSeq) {
        public static Check ok(String runId, int seq) {
            return new Check(true, "令牌有效", runId, seq);
        }

        public static Check invalid(String reason) {
            return new Check(false, reason, null, -1);
        }
    }

    public static String issue(String runId, int checkpointSeq, String approvalId) {
        String payload = runId + ":" + checkpointSeq + ":" + approvalId;
        String enc = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return "RS." + enc + "." + checksum(payload);
    }

    public static Check validate(String token, String runId, int checkpointSeq) {
        if (token == null || token.isBlank()) {
            return Check.invalid("缺少恢复令牌");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !"RS".equals(parts[0])) {
            return Check.invalid("令牌格式不合法");
        }
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return Check.invalid("令牌无法解码");
        }
        if (!checksum(payload).equals(parts[2])) {
            return Check.invalid("令牌签名校验失败（疑似篡改）");
        }
        String[] fields = payload.split(":");
        if (fields.length != 3) {
            return Check.invalid("令牌内容不完整");
        }
        String tokenRunId = fields[0];
        int tokenSeq;
        try {
            tokenSeq = Integer.parseInt(fields[1]);
        } catch (NumberFormatException e) {
            return Check.invalid("令牌中的检查点序号不合法");
        }
        if (!tokenRunId.equals(runId)) {
            return new Check(false, "跨单恢复被拒绝：令牌属于 " + tokenRunId + "，当前 run 是 " + runId,
                    tokenRunId, tokenSeq);
        }
        if (tokenSeq != checkpointSeq) {
            return new Check(false, "检查点不匹配：令牌绑定 #" + tokenSeq + "，当前 #" + checkpointSeq,
                    tokenRunId, tokenSeq);
        }
        return Check.ok(tokenRunId, tokenSeq);
    }

    private static String checksum(String payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 3; i++) {
                sb.append(String.format("%02X", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("令牌校验和计算失败", e);
        }
    }
}
