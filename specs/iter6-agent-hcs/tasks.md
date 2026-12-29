# 任务清单和验证顺序

> **2026 年 12 月 29 日更新**　以下保留 12 月 16 日的记录。后续[课程验收页](https://github.com/sebestp/coursewise/wiki/第5组-·-成果验收)已确认四项接口登记。当前版本、手机号演示范围和 261 项回归结果见[最终交付记录](../../docs/agent/iter6-v1.1.md)。

每项由胡成溯负责。以执行结果和[验收条件](spec.md)核对。提交按规格、设计、任务、测试、实现、复核排序，未取得的外部结果保持未勾选。

> 2026-12-16 修订：T01、T03、T07 拆为子条（编号前缀不变，[verification](verification.md) 的引用仍有效）；补「产出物」「阻塞」两列，判定依据改为可核对的具体测试或数字；T06 改为「离线工具」，真实问答归 T08；新增 T10 组内复核与合入。

| 完成 | 编号 | 工作 | 对应规格 | 产出物（文件 / 测试） | 判定依据 | 阻塞 |
|---|---|---|---|---|---|---|
| [x] | T01a | 在 `iter6` 起点 `c52e3b9` 建立 Java 17 回归基线 | 全部（基线） | 无代码改动；结果记入 verification「原始基线」 | `clean test`：26 个测试类、**243 项通过**，0 失败 0 错误 | — |
| [x] | T01b | 只加测试、不改主代码，写出能复现问题的失败用例 | G1–G8、Q1–Q8 | `AgentGatewayTest`、`ModelDeadlineTest` | 26 项中 **8 项失败**（名单见①），其余 18 项通过 | — |
| [x] | T02 | 统一发现文档地址与版本字段的错误路径；验证四类接口入口鉴权顺序 | G1–G4 | `gateway/AgentDiscovery`、`gateway/AgentFilter`、`gateway/AgentFailure`、`gateway/AgentAdvice` | `discoveryListsPublicEndpoints`、`versionAndUuidAreMandatory`、`invalidVersionsAreReportedBeforeAnyOperation`、`allAgentPathsRequireToken`、`oldWebStoreStillAccessible`、`noReplayWithoutAuthenticationOrCorrectVersion` 通过 | — |
| [x] | T03a | 按接口资源做独立重试：新键 `v2:{路径摘要}:{UUID}`，旧记录按 UUID 兼容读取 | G5、G6a、G6b、G8 | `gateway/AgentReplay`、`schema/agent-gateway.sql`、`AgentReplayTest` | `replayAndConflict`、`chatAndActualCartMayReuseOneUuidIndependently`、`successfulResponsesFromTheOldDatabaseStayReplayable`、`twoIndependentResultsPersistAfterReopeningDatabase` 通过 | — |
| [x] | T03b | 同键并发串行；写入失败回滚且不写重放表；换键重复完成返回原订单 | G5、G7a、G7b | `gateway/AgentReplay`（分段锁、事务）、`gateway/AgentAdvice` | `concurrentRetriesInvokeModelOnce`、`createPreservesStatusAndWritesOnce`、`transactionRollsBackEvenWhenControllerAdviceHandlesError`、`apiFailureCanBeRetriedWithoutLeakingProviderError` 通过 | — |
| [x] | T04 | 问答请求对非法类型、角色、空内容与不可售商品提前报错 | Q6a–f、Q7 | `gateway/MerchantChat`（入参校验）、`gateway/AgentAdvice` | `wrongScalarTypeAndBadHistoryReportExactFields`、`validatesJsonAndHistory`、`rejectsInvisibleProducts`、`policyQuestionsNeedNoProduct` 通过；回环模型调用 0 次 | — |
| [x] | T05 | 模型输入白名单、定制与售后指引、完整回复预算与出参校验 | Q1–Q5、Q7、Q8a–d | `gateway/MerchantChat`、`gateway/DeepSeekClient`、`ModelDeadlineTest` | `feedProductFactsAndFollowUpStaySeparateFromPolicyAndPrivateFields`、`invalidOrInterruptedAnswersCannotBecomeSuccessfulReplays`、`retriedQuestionRecoversAfterModelFailure`、`timeoutHasDistinctError`、`blankMerchantKeyFailsClosed`、`noSecretNoFakeAnswer`、`responseBodyMustAlsoFitInTheTimeBudget` 通过 | — |
| [x] | T06 | 提供可重复的**离线验收工具**（题面、请求号、会话与历史可复现；`-Live` 才走真实模型） | Q1–Q5（离线校验）、G1–G8（联调路径） | `scripts/verify-agent.ps1`、`run-agent.bat`、`01-离线验收.bat` / `02-真实问答验收.bat`、`docs/agent/胡成溯-接入与演示.md` | 已离线校验五个题面、五个独立请求号、四个会话和一次带历史追问；**不调用计费模型**（真实问答见 T08） | — |
| [x] | T07a | 集成回归 | G1–G8、Q1–Q8 | 全部模块；结果记入 verification「最终回归与打包」 | `clean verify`：**28 个测试类、254 项通过**，0 失败 0 错误 0 跳过；比小组基线多 11 项 | — |
| [x] | T07b | 打包、启动 JAR 后走真实 HTTP | 全部 | `online-shopping-group5.jar`、`target/agent-reports/check-*.html` | 独立样例库启动：离线入口 **11 项通过**；临时文件库跨两次 Java 进程核对 **12 个条件**通过；JAR SHA-256 见 verification | — |
| [x] | T07c | 整理验收报告、使用说明与交付版本 | 验收规则 | `specs/iter6-agent-hcs/verification.md`、`docs/agent/胡成溯-接入与演示.md`、`docs/agent/第6次迭代-胡成溯测试记录.md`、`review.md`、`00-评审速览.html` | 命令、版本、通过数与局限齐全；「待验」项单列；文档互链（运行方法 / 规格 / 设计 / 任务）可达 | — |
| [x] | T08 | 用已配置的国产大模型执行五个在售商品问题并核实回答 | Q1–Q5 | `verify-agent.bat -Live`；报告 `target/agent-reports/check-20261216-225031-678.html` | **2026-12-16 22:50 执行**：Q1–Q5 按「必含 / 禁含」人工核对 **5/5 通过**；耗时 1718 / 653 / 1514 / 574 / 768 ms | — |
| [ ] | T09 | 在老师平台登记并从平台侧测试连接与转接 | 外部验收 | 商家接入页登记（含商家密钥、四个入口地址）；平台返回与截图 | 以老师平台返回和脱敏截图为准（含「测试连接」结果） | 公网部署已完成并通过外网复核（见 verification「公网部署与复核」）；课程 Wiki（12-15 版）列出的商家接入域名 2026-12-16 23:5x 仍 NXDOMAIN，无法进入商家接入页登记/测试连接 |
| [x] | T10 | 组内复核并合入 `iter6` | 全部 | `AgentReplay` / `AgentFilter` 复核；PR #8（`hcs/iter6-sdd` → `iter6`，合并提交 **`c8aa9bf`**） | 复核通过；已合入 `iter6`；本地 254 项测试通过 | — |

**脚注**

① T01b 的 8 项失败名单（改代码前的旧实现）：`discoveryListsPublicEndpoints`、`versionAndUuidAreMandatory`、`invalidVersionsAreReportedBeforeAnyOperation`、`chatAndActualCartMayReuseOneUuidIndependently`、`feedProductFactsAndFollowUpStaySeparateFromPolicyAndPrivateFields`、`wrongScalarTypeAndBadHistoryReportExactFields`、`invalidOrInterruptedAnswersCannotBecomeSuccessfulReplays`、`responseBodyMustAlsoFitInTheTimeBudget`。

**状态口径**：已勾 `T01a–T08`、`T10` 共 13 项（T10 依据 PR #8 合并提交 `c8aa9bf`）；`T09` 未勾并写明阻塞条件，不计入自动化通过数。T01a 的 243 项与 T07a 的 254 项均为同一 `clean test/verify` 口径，差值 11 项的说明见 verification。

本地结果见 [验收记录](verification.md)。
