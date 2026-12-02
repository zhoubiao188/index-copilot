# Index Copilot

> 让 AI 提索引建议，但别让它直接改库。
>
> **LLM 只提名，规则负责校验，影子库负责实测，最后停在人工审批门。**
>
> 配套文章（CSDN）：[别再让大模型直接写 CREATE INDEX](https://blog.csdn.net/qwe86314/article/details/171757114)

![架构](docs/architecture.png)

一个可运行的慢查询索引顾问：Spring Boot 3.5 + Spring Cloud Gateway + Vue 3 / React 18，默认 H2 零依赖启动，也可以切到真实 MySQL 8.4 影子库。没有 API Key 也能跑通，因为默认使用确定性的规则提名器；配置 OpenAI 兼容模型后，模型只多了一个“提名”职责，仍然不能生成或执行 DDL。

---

## 30 秒看结果

环境：MySQL 8.4.13，`orders` 表 500,000 行，预热 10 次，40 个样本，每个样本连续执行 5 次。

| 轮次 | 修改前 p95 | 修改后 p95 | 降幅 |
|---|---:|---:|---:|
| 1 | 119.700 ms | 0.437 ms | 99.6% |
| 2 | 131.363 ms | 0.283 ms | 99.8% |

执行计划前后对比：

```text
-- before
type=ALL  key=null  rows=496860  filtered=0.33
Extra=Using where; Using filesort

-- after
type=range  key=idx_orders_tenant_id_status_created_at  key_len=78  rows=150
Extra=Using index condition; Backward index scan
```

推荐索引：

```sql
CREATE INDEX idx_orders_tenant_id_status_created_at
ON orders (tenant_id, status, created_at);
```

注意：这只是**影子库**里的 DDL。系统不会连接生产库，也不会自动执行它。

---

## 为什么不能让模型直接给 DDL

把慢 SQL 和表结构丢给大模型，让它输出一条 `CREATE INDEX`，看起来很短，实际有四个坑：

1. **列可能不存在**：模型会“顺手”编一个 `created_time`。
2. **顺序可能反了**：联合索引 `(created_at, tenant_id, status)` 和 `(tenant_id, status, created_at)` 是两种完全不同的东西。
3. **忽略现有索引**：可能重复创建一个已被现有索引前缀覆盖的索引。
4. **只算读、不算写**：索引会放大写入成本、占用磁盘、拖慢 DDL，模型不会替你承担。

所以这个项目把“建议”拆成四道门：

| 门 | 做什么 | 代码 |
|---|---|---|
| 输入门 | 只允许单表 SELECT，拒绝注释、多语句、子查询、JOIN、OR | `guard/SqlGuard.java` |
| 静态门 | 列白名单、最多 4 列、重复列、现有索引前缀检查；DDL 由服务端生成 | `planner/IndexValidator.java` |
| 实测门 | 在影子库 `CREATE INDEX`，跑 EXPLAIN + p50/p95，测完 `finally` 删除 | `lab/ShadowLab.java` |
| 审批门 | 只返回生产 DDL 与回滚语句，不执行；审批状态可查询 | `approval/ApprovalService.java` |

验收规则写死在代码里：

```text
EXPLAIN 计划使用候选索引
AND p95 下降
AND p95 提升 >= 30%
```

三个条件同时满足才算 `ACCEPTED`。否则候选被标记 `REJECTED`，或者整体停在 `NO_IMPROVEMENT`。

---

## 架构

```mermaid
flowchart LR
  V[Vue 3 Console] --> G[Spring Cloud Gateway :9000]
  R[React 18 Console] --> G
  G --> A[Advisor Service :8080]
  A --> S[SQL Guard + Schema Registry]
  A --> P[Index Planner<br/>Mock rules / OpenAI-compatible]
  A --> O[Agent Orchestrator + SSE]
  O --> L[Shadow Lab<br/>MySQL 8.4 / H2]
  O --> H[Approval Gate]
  H -. 生产 DDL，不执行 .-> D[DBA / Release Pipeline]
```

一次分析的 SSE 事件顺序：

```text
sql.guard
schema.inspect
explain.before
benchmark.before
llm.propose
index.validate
index.apply_shadow
explain.after
benchmark.after
index.decision
index.drop_shadow
approval.wait
```

每个事件都包含 `tool`、`status`、`summary`、`durationMs` 和结构化的 `data`。前端的结论卡片不是模型写的，而是从这些事件里拼出来的。

---

## 快速开始

### 0. 环境

- JDK 17+
- Maven 3.9+
- Node.js 18+（只跑后端可以跳过）
- MySQL 8.4（可选；默认 H2 内存库）

### 1. 零依赖模式（H2）

```bash
mvn -q -DskipTests package

# 终端 1：顾问服务，启动时生成 50 万行演示数据
java -jar advisor-service/target/advisor-service-1.0.0.jar

# 终端 2：Spring Cloud Gateway
java -jar gateway/target/gateway-1.0.0.jar

# 终端 3：Vue 控制台
cd web-vue && npm install && npm run dev
# http://localhost:5173

# 终端 4：React 控制台
cd web-react && npm install && npm run dev
# http://localhost:5174
```

打开任一控制台，点击「运行诊断」。默认演示 SQL：

```sql
SELECT id, user_id, amount, created_at
FROM orders
WHERE tenant_id = 42
  AND status = 'PAID'
  AND created_at >= '2026-06-01 00:00:00'
ORDER BY created_at DESC
LIMIT 20
```

### 2. 真实 MySQL 影子库

```bash
mysql -uroot -e "CREATE DATABASE index_copilot CHARACTER SET utf8mb4"

java -jar advisor-service/target/advisor-service-1.0.0.jar \
  --spring.profiles.active=mysql
```

`application-mysql.yml` 默认连接 `127.0.0.1:3306/index_copilot`，用户 `root`、空密码。换成你自己的连接时，改这个文件或通过环境变量覆盖：

```bash
SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/index_copilot?useSSL=false&serverTimezone=Asia/Shanghai' \
SPRING_DATASOURCE_USERNAME=root \
SPRING_DATASOURCE_PASSWORD=your_password \
java -jar advisor-service/target/advisor-service-1.0.0.jar --spring.profiles.active=mysql
```

> H2 的 `MODE=MySQL` 只是零依赖演示。真实 MySQL 的优化器、统计信息、索引下推行为不同，**性能结论以 MySQL/生产同构环境为准**。

### 3. 可选：接入 OpenAI 兼容模型

默认 `llm.enabled=false`，使用 `MockIndexProposalEngine` 的确定性规则。要启用模型提名：

```bash
java -jar advisor-service/target/advisor-service-1.0.0.jar \
  --llm.enabled=true \
  --llm.base-url=https://api.openai.com/v1 \
  --llm.api-key=sk-... \
  --llm.model=gpt-4o-mini
```

模型调用失败、返回非法 JSON、列名越界时，会自动回退到规则引擎，并在事件里标记 `mock-fallback`。无论走哪条路，候选都要过静态门和实测门。

---

## API

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/analyses` | `{"sql":"SELECT ..."}` → `202 {"id":"..."}` |
| `GET` | `/api/analyses/{id}` | 当前状态、步骤、候选、指标、DDL |
| `GET` | `/api/analyses/{id}/events` | SSE；事件名 `step` / `done` |
| `POST` | `/api/analyses/{id}/approve` | `{"approver":"dba","note":"..."}` |
| `POST` | `/api/analyses/{id}/reject` | 同上 |
| `GET` | `/api/demo` | 演示 SQL、数据量 |
| `GET` | `/api/schema` | 真实 JDBC 元数据 |
| `GET` | `/actuator/health` | 健康检查 |

用 curl 跑一遍：

```bash
ID=$(curl -s -X POST http://localhost:9000/api/analyses \
  -H 'Content-Type: application/json' \
  -d '{"sql":"SELECT id FROM orders WHERE tenant_id = 42 AND status = '"'"'PAID'"'"' ORDER BY created_at DESC LIMIT 20"}' \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

curl -N http://localhost:9000/api/analyses/$ID/events
curl http://localhost:9000/api/analyses/$ID
```

---

## 安全边界

这不是“给 AI 一个数据库账号”的 Demo。它的边界是刻意写死的：

- **只读**：SQL 必须以 `SELECT` 开头，任何写关键字、注释、多语句、子查询、JOIN、OR 都会被拒绝，且不会触达数据库。
- **单表**：第一版只支持一张演示表 `orders`；能力边界写进 `SqlGuard`，解析不了就不建议。
- **列白名单**：候选索引只能使用 JDBC 元数据里真实存在的列；最多 4 列。
- **DDL 不由模型拼**：索引名是 `idx_<table>_<columns>`，由服务端生成；列名通过正则与 schema 双重校验。
- **只在影子库执行**：`ShadowLab` 的 `applyIndex` 只操作影子数据源；`finally` 里 `DROP INDEX`。
- **串行实测**：`Semaphore(1)` 保证同一时间只有一个分析在改影子库，避免基准互相污染。
- **验收有阈值**：计划必须使用索引，p95 必须下降且提升 ≥ 30%。
- **审批不执行**：`approve` 只改状态并返回 DDL/回滚语句；进程里没有生产连接。

一个刻意的取舍：默认用 `MockIndexProposalEngine`，不是因为它“更聪明”，而是因为它**可复现**。模型是可选增强，不是正确性的前提。

---

## 项目结构

```text
index-copilot/
├── advisor-service/
│   ├── src/main/java/com/example/indexcopilot/
│   │   ├── agent/          # Agent 编排、SSE 事件、分析状态
│   │   ├── api/            # REST/SSE 控制器、请求校验
│   │   ├── approval/       # 人工审批门
│   │   ├── guard/          # SQL 安全守卫与查询形状解析
│   │   ├── lab/            # 影子库、EXPLAIN、基准测试
│   │   ├── planner/        # 规则/LLM 提名、索引校验
│   │   ├── schema/         # JDBC 元数据读取
│   │   └── store/          # 最近分析 + SSE emitter
│   └── src/test/java/      # 28 个测试
├── gateway/                # Spring Cloud Gateway
├── web-vue/                # Vue 3 控制台
├── web-react/              # React 18 控制台
├── docs/                   # 架构图、界面截图
└── docker-compose.yml      # 可选 MySQL 8.4
```

核心文件：

- `guard/SqlGuard.java`：单表 SELECT 白名单、条件解析、列校验
- `planner/IndexValidator.java`：列数、非法标识符、现有索引前缀
- `lab/ShadowLab.java`：建表/造数/EXPLAIN/基准/CREATE INDEX/DROP INDEX
- `agent/AgentOrchestrator.java`：工具调用顺序、验收规则、SSE 推送
- `store/AnalysisStore.java`：事件回放与订阅
- `approval/ApprovalService.java`：审批/驳回

---

## 测试

```bash
mvn test
```

当前 28 个测试全绿：

- `SqlGuardTest`：12 个，覆盖写操作、多语句、注释、子查询、JOIN、OR、未知列、`IN`、字符串里的 `AND`
- `IndexPlannerTest`：7 个，覆盖候选顺序、去重、覆盖索引、列数上限、未知列
- `ShadowLabTest`：2 个，真实 H2 元数据、EXPLAIN 前后、索引创建/删除
- `AgentFlowTest`：3 个，完整链路、审批幂等、危险 SQL 拦截
- `ApiIntegrationTest`：4 个，HTTP 提交、轮询、审批、参数校验、demo/schema

前端构建：

```bash
cd web-vue && npm run build
cd web-react && npm run build
```

---

## 界面

Vue 3 控制台（时间线 + 审批）：

![Vue console](docs/vue-console.png)

React 18 控制台（证据账本 + 候选对比）：

![React console](docs/react-console.png)

两个前端共用同一套 API：POST 创建分析，SSE 订阅步骤，GET 回读最终视图，POST 审批。

---

## 生产化还要补什么

这个仓库是“可复核的索引建议”参考实现，不是一键上生产的 DBA 机器人。真正落地前至少还要：

1. **换成生产同构的只读副本/影子库**：MySQL 版本、参数、字符集、统计信息一致；不要在 H2 上做最终决策。
2. **在线 DDL**：大表用 `pt-online-schema-change` / `gh-ost`，评估锁、复制延迟、磁盘与 binlog 体积。
3. **写放大与索引预算**：每个索引都要算写入成本；限制单表索引数量与总字节数。
4. **选择性/基数**：低基数列（如 `status`）单独建索引通常没意义；联合索引顺序要结合等值/范围/排序。
5. **统计信息**：`ANALYZE TABLE`、直方图、参数化查询；同一 SQL 不同参数可能走不同计划。
6. **覆盖索引**：如果查询只取少数列，评估把 SELECT 列放进索引，减少回表。
7. **工作负载级评审**：单条 SQL 的收益可能伤害其他查询；至少跑一遍核心 workload 的 p95。
8. **审批与审计**：谁在什么时候批准了哪条 DDL、对应哪次实测、回滚语句是什么，要能追溯。
9. **数据脱敏**：影子库不要直接复制生产敏感数据；必要时用合成数据。
10. **隔离**：每个目标库独立 lab，不要让两个分析共享同一个索引命名空间。

---

## License

MIT
