# 第 6 次迭代 · 胡成溯验收记录

2026-12-16，Windows 本机。小组集成起点 [c52e3b9](https://github.com/xiaochu-dev/online-shopping-group5/commit/c52e3b98fcdef0226f110647a1d2af6ba363c7bc)。本次实现覆盖平台接入和商品问答。外部模型内容和老师平台登记另行核对。

## 从规格到测试

| 阶段 | 执行内容 | 结果 |
|---|---|---|
| 原始基线 | Java 17.0.21.1、Maven 3.9.9，运行 `clean test` | 26 个测试类，243 项通过 |
| 先写验收用例 | 保持原业务代码，执行新版 `AgentGatewayTest` 和 `ModelDeadlineTest` | 26 项中 8 项未通过。下表列出实际差异 |
| 修正接入和问答 | 加入组选购、结算模块执行四个类 | 45 项通过，其中 26 项为上述专项测试 |
| 补充持久化与并发检查 | 使用文件 SQLite 重开连接池，检查等待模型时的单连接使用情况 | `AgentReplayTest` 2 项通过 |
| 最终回归与打包 | 在 JDK 17 执行 `clean verify` | **28 个测试类，254 项通过，失败 0、错误 0、跳过 0**。其中本模块 28 项，选购 8 项，结算 11 项 |
| 实际进程 | 启动 JAR 后走 HTTP，使用独立样例库 | 离线入口 11 项通过。另用临时文件库跨两次 Java 进程核对 12 个条件，均通过 |

以上各轮存在重叠，不累加为总测试数。最终回归比当前小组基线多 11 项。前期排障中清除了测试进程的空地址变量；默认 JDK 25 与项目的 Mockito/Byte Buddy 版本不兼容，正式测试用项目指定的 JDK 17。桌面验收入口也在 Java 25 下完成，Windows PowerShell 的模块加载问题已修正。

## 旧行为和修复证据

以下测试在改生产代码前已经运行过一次。测试数据和模型回复来自本地替身。

| 规格 | 旧代码实测表现 | 验收结果及测试方法 |
|---|---|---|
| G1 | 只设置商城公共根地址后，发现文档仍给出本机地址 | `discoveryListsPublicEndpoints` 检查商品、购物车、结算、问答四个地址 |
| G3 | 未传版本时 `param` 为 `API-Version` | `versionAndUuidAreMandatory` 要求 `$.headers.API-Version` |
| G3 | 错误版本也给出旧字段路径 | `invalidVersionsAreReportedBeforeAnyOperation` 覆盖五类入口 |
| G6 | 问答后使用同一编号建车，由于全表按编号查找，实际得到 409 | `chatAndActualCartMayReuseOneUuidIndependently` 验证独立创建、各自重放及改内容冲突 |
| Q1～Q5、Q7 | 传给模型的系统规则缺少回 Web 定制与已结束订单指引 | `feedProductFactsAndFollowUpStaySeparateFromPolicyAndPrivateFields` 核对真实商品服务输出、精确元价、规则和历史，过滤会话和买家字段 |
| Q6 | 数字问题被自动转换成字符串，得到 HTTP 200 | `wrongScalarTypeAndBadHistoryReportExactFields` 返回 400，定位到具体字段，并断言模型未被调用 |
| Q8 | 模型把数字放在答案字段里，网关仍返回 HTTP 200 | `invalidOrInterruptedAnswersCannotBecomeSuccessfulReplays` 拒绝非文本、空白、异常终止与非 JSON 答复，后续有效重试成功 |
| Q8 | 模型发出响应头后暂停约 3 秒，超过 650 ms 的测试限时仍得到答复 | `responseBodyMustAlsoFitInTheTimeBudget` 断言已发出响应头和首字节后仍会触发 504。生产等待上限为 8 秒 |

## 一条可以当场复现的交易

1. `verify-agent.bat` 启动隔离商城。远山保温杯单价 89 元、库存 5，购买 2 件。购物车和结算复用一个编号，均创建成功。结算前库存保持 5。
2. 完成下单，结算会话为 `completed`。独立文件库实测订单状态为 `pending_payment`。重试同一请求返回原状态码、原响应和重放头。
3. 更换请求编号再次完成原会话，返回 409、`ORDER_ALREADY_EXISTS`、原订单和重放头。重启后订单数 1，购物车数 1，会话数 1，库存 3，支付记录 0。
4. 旧数据库按 UUID 保存的响应仍可精确重放。若旧记录摘要与请求不同，由于旧记录没有独立路径信息，返回 409，防止不确定的写入被再次执行。新记录可按资源独立重放。

## 实际问答与外部验收

| 项目 | 当前证据 | 下一步 |
|---|---|---|
| 真实模型的五个问题 | 已离线校验题目、五个独立请求号、四个会话和一次带历史的追问。没有调用计费模型 | 在已配置模型的环境运行 `.\verify-agent.bat -Live`。按照 [Q1～Q5](spec.md) 逐条判断，并保留回答与耗时 |
| 老师平台 | 2026-12-16 20:02 本机仍无法解析[课程 Wiki](https://github.com/sebestp/coursewise/wiki/Agent%2B智能体架构升级需求)列出的商家接入域名 | 得到有效入口后，使用实际部署的商城密钥分阶段测试连接和登记 |
| 公网版本 | 本次在本地独立分支实现和验证 | 交付给小组审核，合并部署后再用公网商品做一次复核。本轮没有覆盖线上商城 |

本次交付 JAR 的 SHA-256 为 `0c4763222ebb94c738335773a0a33e5f608cca09a76f2675894981fc0af6c810`。本地重新打包时产物时间戳可能改变，文件摘要以各自构建的报告为准。

[运行方法](../../docs/agent/胡成溯-接入与演示.md) · [规格](spec.md) · [设计](plan.md) · [任务](tasks.md)
