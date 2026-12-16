# 平台接入和商品问答设计

基于[验收规格](spec.md)。保留 Spring Boot 3、Java 17、SQLite 单实例、原部署配置和 DeepSeek。此次不引入新依赖或新服务。

## 入口与返回值

- G1　发现文档复用现有 `AgentPlatformProperties` 的公网根地址。兼容 `SHOP_PUBLIC_BASE_URL`、`AGENT_PUBLIC_BASE_URL` 和已有测试属性。检测已映射的路由，模型未配置时不声明问答能力。
- G2～G4　`AgentFilter` 在业务之前完成鉴权、版本和 POST 编号检查。版本错误按补充协议定位到 `$.headers.API-Version`。字段错误由问答专用处理器生成 JSON 路径，避免改变 Web 表单及其他模块的 JSON 规则。
- G5～G8　重放表保留原主键列。用接口资源路径的摘要和规范化后的 UUID 区分请求，内容指纹仍对原路径、查询串和原始正文计算。相同操作相同编号但不同内容返回冲突。同一编号用于另外的操作可独立执行。旧库按原 UUID 兼容读取，遇到来源不明的旧冲突拒绝覆盖。

```mermaid
flowchart TD
  A[平台请求] --> B{已鉴权且协议有效}
  B -->|否| E[返回结构化错误]
  B -->|是| C{POST 请求}
  C -->|否| D[进入对应业务接口]
  C -->|是| F{当前路径与请求编号是否已成功}
  F -->|同内容| R[返回原状态与响应并标记重放]
  F -->|内容变了| H[409 拒绝复用]
  F -->|未命中| S{商品问答}
  S -->|是| M[读取在售商品，释放数据库连接后请求模型]
  S -->|否| T[在同一事务执行写入和保存成功结果]
  M --> U[只保存成功回复]
```

鉴权、版本和编号检查在查重放表之前完成（缓存命中前先鉴权）。写操作中，即使控制器把业务异常转成了错误响应，网关仍须回滚事务、不把失败写入重放表。用新编号重复完成同一结算会话时，由既有结算控制器返回原订单，网关不得篡改原订单或重复扣库存。

## 商家问答

- Q1～Q5　`MerchantChat` 以 `AgentCatalog` 查询本款在售商品，共用组选购模块的商品编号和价格。把公开商品、历史、当前问题作为独立字段，系统消息规定资料优先级、元与分、定制回 Web、售后条件、没有依据时的回答边界。不在代码中 写死 演示商品的数值。
- Q6　问答请求对字符串字段做局部类型约束。会话号最长 128，商品号 100，问题和每条历史 1000，历史最多 12 条且仅允许 user、assistant。无商品可咨询通用政策，下架或无库存的指定商品不能当通用问题处理。
- Q7～Q8　模型请求只构造白名单字段。商城密钥用于平台，模型密钥只发至 DeepSeek。超时覆盖从请求到读取完整回复，拒绝空白、非文本、截断和异常结束的输出。失败不写入重放表，禁止伪造答案兜底。模型接口遵守 [DeepSeek 对话补全协议](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion)。

## 决策与取舍

| 决策 | 选择 | 被否方案 | 理由与代价 |
|---|---|---|---|
| 幂等键的作用域 | 新键 `v2:{路径摘要}:{UUID}`，同一编号在不同接口互不干扰 | 只用 UUID 当全局键 | 澄清五-05 要求作用域为商户级；代价是旧记录没有路径信息，只能精确命中或拒绝（G8） |
| 重放结果存哪 | SQLite 表 `agent_replay`（状态码与成功响应） | 进程内存 Map | 重启后仍能重放（G5）；代价是需要清理策略（R6） |
| 模型预算 | 默认 8 秒总预算，含读完响应体 | 按 10 秒建议值顶格 | 不超过 10 秒上限并留余量；代价是慢回答判 504（Q8b） |
| 等模型时怎么用数据库 | 先读在售商品，释放连接后再发 HTTP | 在事务内同步等待模型 | SQLite 单连接池下等模型会堵住购物车和结算；代价是问答只能成功后再落重放表 |
| 出参不合格怎么办 | 空白、非文本、截断、非 JSON 一律按上游异常处理（502） | 返回预设文案兜底 | 不用预设答案冒充成功（Q8c）；代价是用户看到错误而非答案 |
| 问答字段的错误定位 | 只对问答请求做局部类型约束，由问答专用处理器输出字段路径 | 改全局异常处理 | 不改变 Web 表单与其他模块的 JSON 规则（G3、Q6） |

## 数据与影响面

**新增 / 变更的数据**

| 文件 | 表 | 要点 |
|---|---|---|
| `schema/agent-gateway.sql` | `agent_replay` | `request_key` 主键（旧行 = UUID，新行 = `v2:{路径摘要}:{UUID}`）；`fingerprint`、`http_status`、`response_body`、`created_at`；保留原列名，旧数据直接可读 |
| 其余 `agent_*` 表（`agent_cart*`、`agent_checkout_*`） | — | 属选购与结算模块，本次不改表结构 |

**网关拦截的路径**

| 路径 | 说明 |
|---|---|
| `GET /.well-known/acp.json` | 发现文档 |
| `/api/agent/**` | 商品 feed、商家问答等 |
| `/carts`、`/carts/**` | 购物车 |
| `/checkout_sessions`、`/checkout_sessions/**` | 结算会话 |

`AgentFilter` 只拦上表路径，其余请求直接放行：既有 Web 页面（商品、购物车、我的订单、后台）不受 `Authorization`、`API-Version`、`Idempotency-Key` 约束。

**明确不改的**

- 不改 Web 登录、购物车、结算页面及接口行为（G2 之后旧商城仍可访问）。
- 不改商品、购物车、结算、库存表的结构，不新增依赖或服务。
- 不改其他模块的异常处理与 JSON 输出规则。
- 不改结算控制器“换键重复完成返回原订单”的逻辑（网关只透传）。

## 风险与测试策略

| 编号 | 风险 | 现状与缓解 | 对应测试 |
|---|---|---|---|
| R1 | 同键并发重试会重复调用模型或重复写入 | 进程内分段锁（256 段，同键串行）+ 数据库主键 + 同事务写入 | `concurrentRetriesInvokeModelOnce`、`createPreservesStatusAndWritesOnce` |
| R2 | 同键改内容、跨接口复用编号 | 新键按路径摘要隔离，内容指纹不同判 409 | `replayAndConflict`、`chatAndActualCartMayReuseOneUuidIndependently` |
| R3 | 旧库记录没有路径，归属不明 | 旧键只精确命中，内容不同拒绝，绝不重做未知写入 | `successfulResponsesFromTheOldDatabaseStayReplayable` |
| R4 | 模型变慢、上游报错、返回截断或乱格式 | 8 秒总预算（含读完响应体）、严格解析、失败不入重放表、可重试 | `ModelDeadlineTest`、`timeoutHasDistinctError`、`invalidOrInterruptedAnswersCannotBecomeSuccessfulReplays`、`retriedQuestionRecoversAfterModelFailure` |
| R5 | 等模型时占住 SQLite 连接，拖住其他请求 | 读取并释放连接后再请求模型 | `waitingForModelLeavesSingleSqliteConnectionAvailableForCheckout` |
| R6 | `agent_replay` 只增不删，长期占磁盘 | 本轮只保存成功响应缩小体量，**尚无自动清理**（列为遗留，见下） | — |
| R7 | 商城密钥、买家字段、会话标识泄漏到模型 | 请求字段白名单；密钥只用于鉴权；错误不回显上游原文 | `feedProductFactsAndFollowUpStaySeparateFromPolicyAndPrivateFields`、`noSecretNoFakeAnswer` |
| R8 | 没配模型或配置为空时给出假答案 | 未配置返回 503；空白商城密钥直接拒鉴权 | `blankMerchantKeyFailsClosed`、`noSecretNoFakeAnswer` |

**未纳入自动测试、留到现场验收的**

- R6 的清理策略（下次迭代补定时清理或按 `created_at` 删除）。
- 真实模型答题质量（T08，`verify-agent.bat -Live`）。
- 平台登记与连通性（T09）。

## 验证和交付

1. 固定原始版本跑原有测试，补充与规格对应的失败用例并保留差异。
2. 按模块修复，使用 MockMvc、隔离 SQLite 和回环 HTTP 模型检查请求、响应、重试次数、超时及订单结果。集成测试使用真实商品、购物车和结算代码。
3. 用干净构建复跑全量测试，使用 Java 17 在回环地址验证打包结果。记录命令、版本、通过数、局限。
4. 另提供固定商品的真实问答验收工具，输出人工可复核的证据。模型调用与老师平台登记分开验收。没有密钥时只验证离线路径。
