# approval-gateway · 人工审批门禁网关

把"要不要让人拍板"做成流程里的真实暂停点：敏感动作挂起、队列持久化、三态决策、超时升级、恢复令牌绑定 runId 与检查点，防止跨单恢复与重复决策。

后端 Spring Boot 3.2.5 + Java 17，前端原生 HTML/CSS/JS（零 CDN），队列与审计用本地 JSON 持久化。

---

## 一、这个项目想解决什么

Agent 自动跑到"要花钱 / 要动数据"的那一步时，不能自己决定。真实系统的做法是挂起等人，但这一挂会带出一堆工程问题：

- 服务重启后，检查点还写着"待审批"，审批记录却没了 → 单据永久卡死；
- 审批人点两次"通过"，流程被恢复两次，下游重复执行；
- 一张单的批准令牌被拿去恢复另一张单；
- 审批没人看，单子躺三天；
- 审批人催了十遍还是同一个人，最后干脆不看。

这个项目把上面每一条都做成了可运行的代码，并给出一个能点、能看、能截图的工作台。

---

## 二、核心工程点

### 1. 挂起是真实暂停，不是弹窗

`Gate.suspend()` 做四件事：

1. 按 `ApprovalPolicy` 判断该动作是否必须审批（动作阈值 + 所需角色）；
2. 生成 `ApprovalRequest`（PENDING）落盘；
3. 生成 `ResumeToken` 并绑上 `runId + checkpointSeq`；
4. 把 run 置为 `SUSPENDED`，写一条审计。

低于阈值的动作直接 `auto_pass` 并记审计——**能自动放行的绝不硬拦**，否则审批会被当成噪音。

### 2. 三态决策：通过 / 驳回 / 要求修改

很多系统只有两态，导致"其实不算通过、也不算驳回"的单子只能被塞进驳回里。
这里第三种状态 `CHANGES_REQUESTED` 把 run 退回发起人，改完可重新提交，审计里也能区分"被否"和"要改"。

状态机白名单：

```
SUSPENDED ──► APPROVED ──► EXECUTED
    ├───────► REJECTED
    └───────► CHANGES_REQUESTED ──► SUSPENDED
```

`REJECTED → EXECUTED` 这类跳步会被 `requireTransitionTo` 直接拒绝。

### 3. 队列必须持久化

队列落在 `data/approvals/queue.json`，服务重启后 `@PostConstruct` 重新加载。
否则就会出现最经典的死锁：检查点说"待审批"，队列里没有这条记录，人既批不了也驳不了。

重复决策由队列层兜底：`status != PENDING` 直接抛 `该审批已处理，不能重复决策`，状态不会被覆盖。

### 4. ResumeToken：绑定 runId + 检查点序号

令牌是自包含的：`RS.<Base64(runId:seq:approvalId)>.<6 位校验和>`。

- 拿 A 单的令牌去恢复 B 单 → `跨单恢复被拒绝：令牌属于 RUN-701，当前 run 是 RUN-9999`；
- 检查点序号不一致 → `检查点不匹配：令牌绑定 #6，当前 #8`；
- 令牌被改一个字符 → `令牌签名校验失败（疑似篡改）`。

因为校验和是算出来的、payload 在令牌里，服务重启后依然能校验，不依赖内存里的令牌表。

### 5. 超时升级 + 催办只发一次

- 超过 `agent.escalate-minutes`（默认 15 分钟）未处理 → 标记 `escalated`，界面红边框 + 「已升级」，**但绝不自动放行**；
- 催办有去重：第二次调用返回 `sent=false`，避免把审批人骚扰到彻底不看。

### 6. 审计

挂起、决策、催办、升级、令牌拒绝全部落盘（`data/approvals/audit.json`）。审批是"人做的决定"，比机器动作更需要回答"谁、何时、凭什么"。

---

## 三、架构

```
┌──────────────────────────────────────────────────────────────┐
│  浏览器工作台（原生 HTML/CSS/JS）                              │
│  KPI ×5 │ 待审批队列（卡片/超时红框） │ 审批详情（三态按钮）     │
│         │ 恢复令牌校验 │ 审批历史时间线 │ 审计日志             │
└───────────────────────────┬──────────────────────────────────┘
                            │ REST /api
┌───────────────────────────▼──────────────────────────────────┐
│  Gate（门禁编排）                                              │
│  suspend → PENDING/令牌/run=SUSPENDED                         │
│  decide  → APPROVE / REJECT / REQUEST_CHANGES                 │
│  resume  → 令牌校验(runId + seq) → EXECUTED                   │
└──┬───────────────┬────────────────┬──────────────────┬───────┘
   │               │                │                  │
┌──▼──────────┐ ┌──▼────────────┐ ┌─▼──────────────┐ ┌─▼─────────────┐
│PendingQueue │ │ApprovalPolicy │ │ResumeToken     │ │AuditTrail     │
│持久化队列   │ │阈值+角色      │ │自包含+校验和   │ │落盘审计       │
│超时/催办    │ │L1/L2/L3 分档  │ │防跨单/篡改     │ │重启可读       │
└─────────────┘ └───────────────┘ └────────────────┘ └───────────────┘
```

---

## 四、目录结构

```
approval-gateway/
├── pom.xml
├── src/main/java/com/myzhgjb/approvalgateway/
│   ├── ApprovalGatewayApplication.java
│   ├── policy/      ActionType（动作→角色+阈值）、ApprovalPolicy
│   ├── domain/      ApprovalRequest、Decision（三态）、RunStage、GateRun
│   ├── queue/       PendingQueue（持久化 + 升级 + 催办）
│   ├── token/       ResumeToken（自包含令牌 + 校验和）
│   ├── audit/       AuditTrail
│   ├── gate/        Gate（挂起/决策/恢复/统计/演示数据）
│   └── api/         ApprovalController
├── src/main/resources/
│   ├── application.yml
│   └── static/      index.html / style.css / app.js
├── src/test/java/... ApprovalGateTest（18 项）
└── screenshots/
```

---

## 五、运行

### 1. 环境要求

JDK 17+、Maven 3.8+，无需数据库与 Docker，离线可跑。

### 2. 打包

```bash
mvn clean package -DskipTests
```

实测输出（节选）：

```
[INFO] Building approval-gateway 1.0.0
[INFO] --- spring-boot:3.2.5:repackage (repackage) @ approval-gateway ---
[INFO] Replacing main artifact with repackaged archive
[INFO] BUILD SUCCESS
```

产物：`target/approval-gateway-1.0.0.jar`（约 21 MB）

### 3. 启动

```bash
java -jar target/approval-gateway-1.0.0.jar --server.port=8113
```

实测输出（节选）：

```
2026-12-08T12:12:39.512+08:00  INFO  --- [main] o.s.b.w.embedded.tomcat.TomcatWebServer : Tomcat started on port 8113 (http)
2026-12-08T12:12:39.621+08:00  INFO  --- [main] c.m.a.ApprovalGatewayApplication       : Started ApprovalGatewayApplication in 3.1 seconds
```

首次启动灌 5 条演示数据：3 条待审批（其中 1 条等待 48 分钟已升级）、1 条已批准、1 条要求修改。

### 4. 打开工作台 / 调接口

浏览器访问 <http://localhost:8113>。

```bash
# 挂起一个动作（模拟等待 40 分钟，用于看升级效果）
curl -s -X POST http://localhost:8113/api/requests \
  -H "Content-Type: application/json" \
  -d '{"action":"REFUND","amountYuan":"12800.00","applicant":"孙倩","summary":"客户投诉补偿","backdateMinutes":40}'

# 批准
curl -s -X POST http://localhost:8113/api/approvals/{id}/decide \
  -H "Content-Type: application/json" \
  -d '{"decision":"APPROVE","operator":"财务主管 何静","comment":"凭证齐全"}'

# 用别的 runId 校验同一张单的令牌（应被拒绝）
curl -s -X POST http://localhost:8113/api/token/verify \
  -H "Content-Type: application/json" \
  -d '{"approvalId":"{id}","runId":"RUN-9999","checkpointSeq":6}'

# 扫描超时升级
curl -s -X POST http://localhost:8113/api/approvals/scan-escalation
```

### 5. 跑测试

```bash
mvn test
```

实测输出：

```
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0 -- in com.myzhgjb.approvalgateway.ApprovalGateTest
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

覆盖点：策略阈值与角色、低额自动放行、挂起生成令牌、批准后 EXECUTED、驳回终止、要求修改、重复决策拒绝、令牌跨单/跨检查点/篡改三种拒绝、批准后可恢复、未决策不可恢复、队列重启可读、超时升级不放行、催办一次、审计落盘、看板统计、非法阶段流转。

---

## 六、运行截图

### 1. 待审批队列：一条已升级

![队列](screenshots/01-queue.png)

从图里能看到：

- 左侧三张卡片，第一张「创建采购单 ¥128,000.00」红边框 + 「已升级」，等待 48 分钟；
- 顶部 KPI：待处理 3、今日已批 1、超时升级 1、平均处理 22 分钟、令牌拒绝 0；
- 详情面板三段式：run 阶段（挂起等待 → 已批准 → 已恢复执行，当前停在第一段）、审批详情、恢复令牌；
- 「批准并恢复 / 要求修改 / 驳回」三个按钮对应三态决策；
- 令牌框里是 `RS.…` 自包含令牌，附「用假 runId 验证（应被拒绝）」按钮；
- 底部左侧是审批历史（处理时长 25 分钟 / 20 分钟），右侧审计日志按时间倒序。

### 2. 批准之后：run 恢复执行，跨单令牌被拒

![已批准](screenshots/02-approved.png)

- 同一张单状态变「已批准」，run 阶段三段全部点亮为「已恢复执行」；
- 详情里多了决策时间与审批意见「急单已核对预算，同意采购」；
- 队列剩 2 条，KPI 今日已批 2、超时升级 0（已处理的不再计入）、令牌拒绝 1；
- 审计第一条 `token_check_failed`：**跨单恢复被拒绝：令牌属于 RUN-701，当前 run 是 RUN-9999**；
- 已处理的事项不再显示决策按钮，改为提示"重复提交决策会被后端拒绝"。

---

## 七、接口一览

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/dashboard` | 看板统计 |
| GET | `/api/approvals` | 待审批队列（含升级标记） |
| GET | `/api/approvals/{id}` | 审批详情 + run 阶段 |
| POST | `/api/approvals/{id}/decide` | 三态决策 |
| POST | `/api/approvals/{id}/remind` | 催办（仅一次） |
| POST | `/api/approvals/scan-escalation` | 扫描并标记超时升级 |
| POST | `/api/requests` | 挂起一个新动作 |
| GET | `/api/history` | 已决策记录 + 审计日志 |
| POST | `/api/token/verify` | 校验令牌（跨单演示） |
| POST | `/api/runs/{runId}/resume?token=&seq=` | 用令牌恢复执行 |
| POST | `/api/reset` | 重置演示数据 |

---

## 八、实测数据

| 场景 | 结果 |
|---|---|
| 启动种子数据 | 3 条待审批（1 条 48 分钟已升级）+ 2 条已决策 |
| 平均处理时长 | 22 分钟（1350 秒） |
| 批准一张 12.8 万的采购单 | 状态 APPROVED，run 走 APPROVED → EXECUTED |
| 同一张单再点批准 | 400 + `该审批已处理（APPROVED），不能重复决策` |
| 跨 run 校验令牌 | valid=false，`跨单恢复被拒绝：令牌属于 RUN-701` |
| 检查点序号不匹配 | valid=false，`检查点不匹配：令牌绑定 #6，当前 #8` |
| 篡改令牌末位 | `令牌签名校验失败（疑似篡改）`，tokenRejected +1 |
| 催办两次 | 第一次 sent=true，第二次 sent=false，remindCount 仍为 1 |
| 重启服务 | 队列与审计从 `data/approvals/*.json` 恢复 |

---

## 九、与原版/理想方案的差距

| 维度 | 生产方案 | 本项目 |
|---|---|---|
| 队列存储 | MySQL 表 + 状态索引 | 本地 JSON 文件 |
| 权限校验 | RBAC / SSO，校验审批人是否有该角色 | 只记录角色，未校验登录身份 |
| 通知 | 企业微信/邮件 + 升级到上级 | 仅计数与审计，未接真实渠道 |
| 定时升级 | 定时任务扫表 | 手动/启动时扫描 |
| 并发决策 | 数据库乐观锁（version） | 单实例内存 + 文件锁 |
| 多级审批 | 会签 / 或签 / 逐级 | 单级 |

刻意保留的边界：

- 升级只标记、不放行——超时自动通过是很多事故的源头；
- 催办只发一次，宁可漏催也不做骚扰式重试；
- 令牌自包含但未加密（只做完整性），生产应使用签名 JWT 并加过期时间。

---

## 十、许可

MIT License。代码可自由用于学习与二次开发。

> 本项目为工程演示，所有审批人、金额、单据均为仿真数据。
