# 第 6 次迭代 · 胡成溯验收记录

> **2026 年 12 月 29 日更新**　以下保留 12 月 16 日的记录。后续[课程验收页](https://github.com/sebestp/coursewise/wiki/第5组-·-成果验收)已确认四项接口登记。当前版本、手机号演示范围和 261 项回归结果见[最终交付记录](../../docs/agent/iter6-v1.1.md)。

2026-12-16，Windows 本机。小组集成起点 [c52e3b9](https://github.com/xiaochu-dev/online-shopping-group5/commit/c52e3b98fcdef0226f110647a1d2af6ba363c7bc)。本次实现覆盖平台接入和商品问答。真实模型问答见「实际问答与外部验收」；老师平台登记另行核对。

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
| 真实模型的五个问题 | **2026-12-16 22:50 已用真实 DeepSeek 执行五题**：Q1–Q5 按 [spec.md](spec.md)「必含 / 禁含」人工核对 **5/5 通过**；单题耗时 574–1718 ms；报告 `target/agent-reports/check-20261216-225031-678.html`（下文列出摘要） | 商品资料变更后需重跑；回答原文以该报告为准 |
| 老师平台 | 2026-12-16 20:02、22:50、23:5x 多次核对：课程 Wiki（12-15 版）列出的商家接入域名 `near-literacy-dts-forum.trycloudflare.com` 本机与公网 DNS 均返回 NXDOMAIN | 需老师给出有效入口 + 公网 HTTPS 实例后登记，并完成各阶段「测试连接」 |
| 公网版本 | **23:36 已部署到 https://121.199.167.47（Windows Server 2022）**：JAR `0c476322…` 替换 12-14 旧版 `80dd315`；外网复核通过（见下节） | 老版与数据库备份在服务器 `C:\Users\Administrator\Documents\Group5-iter6-c8aa9bf\before-20261216-233349`；老师在平台登记后做「测试连接」 |

### 真实模型执行结果（2026-12-16 22:50）

模式 `verify-agent.bat -Live`（隔离样例库、商品资料副本「远山保温杯 450mL · 松石绿」，不实际发货/付款）；密钥由本机环境变量 `DEEPSEEK_API_KEY` 提供，未写入仓库或报告。运行时全部接口检查通过，报告见 `target/agent-reports/check-20261216-225031-678.html`。

| 题 | 问题 | 回答摘要 | 耗时 | 人工核对（必含 / 禁含） |
|---|---|---|---|---|
| Q1 | 这款杯子多大？内胆是什么材质？ | 450mL，304 不锈钢双层材质 | 1718 ms | ✅ 含 450 mL、304 双层内胆；未出现 600 mL |
| Q2 | 能免费刻几个汉字？在哪里定制？ | 可免费刻 8 个以内的汉字，定制需回 Web 商城与卖家确认后下单 | 653 ms | ✅ 含 8 个上限、回 Web 确认定制；未承诺已下单 |
| Q3 | 那要多等多久？ | 定制需多等 2 个工作日，是额外等待时间，总交期需回 Web 商城确认 | 1514 ms | ✅ 含额外 2 个工作日；未说成总交付时间 |
| Q4 | 签收后杯盖有问题，在哪里申请售后？ | 在 Web 商城「已结束订单」选对应商品申请售后，填标题、描述、可附图；不保证退款/退货 | 574 ms | ✅ 含已结束订单、选商品、标题/描述/图片；无退款承诺 |
| Q5 | 如果刻 9 个字，需要补多少钱？ | 已超免费上限（8 字），是否加收及金额资料未注明，建议联系卖家 | 768 ms | ✅ 说明资料无法确认价格、建议联系卖家；未编造价格、未把历史当承诺 |

**结论**：五题全部按规格判分通过；Q3 追问正确区分「额外 2 个工作日」与总交期，Q5 未编造超限价格（与「另测 9 个字」的边界用例一致）。

### 公网部署与复核（2026-12-16 23:36 ~ 23:45）

- **部署**：阿里云 ECS Windows Server 2022（`121.199.167.47`）。以 `0c476322…`（本机 JDK 17 构建，42,784,875 B）替换 12-14 旧包 `80dd315`；Caddy 为 Let's Encrypt IP 证书终止 HTTPS，HTTP(80)→HTTPS(443) 308 重定向。旧 `shop.jar`、`Config.ps1` 与 `data/shop.db*` 已备份（路径见上）。部署后 `status.txt`：`PASS Web 200 | ACP 200 | No token 401`，PID 5160，四个能力 `product_feed, carts, checkout, agent`。
- **外网实测**（从本机以真实商家密钥，`API-Version: 2026-11-19`）：

| 项 | 结果 |
|---|---|
| `GET /.well-known/acp.json` | 200；`supported_versions=['2026-11-19']`；`services=['product_feed','carts','checkout','agent']`；endpoints 全为 `https://121.199.167.47/...` |
| `GET /api/agent/feed?page=1&size=10` | 200；`total=6`；首条「远山保温杯 450mL · 松石绿」`price=8900`、`stock=522`；`images=['https://121.199.167.47/uploads/g5-iter6-sage.png']`；图片 HEAD 200（image/png, 68,165 B）；无内网图片 URL |
| `GET /api/agent/products?ids=…` | 200，返回 2 条 |
| 购物车幂等（`POST /carts`） | 201；同键同体重放 201、同 id、`Idempotent-Replayed: true`；`POST /carts/{id}/cancel` 200；再 `GET` 404 |
| 商家问答（真实 DeepSeek） | Q1–Q5 均 200：552 / 519 / 1390 / 1372 / 768 ms；Q1 含 450mL+304 双层；Q2 含 8 字+回 Web 确认；Q3 含额外 2 工作日；Q4 含「已结束订单」+标题/描述/图片、不保证退款；Q5 说明资料未注明、建议联系卖家。均按 [Q1–Q5](spec.md)「必含 / 禁含」通过 |
| 未鉴权 / 错版本 | 无令牌 401 `UNAUTHORIZED`；`API-Version: 2020-01-01` → 400 `INVALID_PARAMS` `param=$.headers.API-Version` |

- **未做/遗留**：① 老师平台仍 NXDOMAIN，`T09` 登记与平台侧「测试连接」未执行；② `attributes` 字段返回 `{}`（商品描述未按「键：值」书写，待补数据）；③ 本次验证只产生 1 次购物车（已取消）和 5 条问答重放记录，未创建订单/未扣库存。
- **启动说明**：SSH 会话内 `Start-Process` 启动的 Java 会随会话退出被回收，因此改用当前 Administrator 的交互式会话启动后移除临时计划任务；以后重启服务器请在远程桌面运行 `C:\Group5Config\2-Start.cmd`（沿用原部署说明）。

本次交付 JAR 的 SHA-256 为 `0c4763222ebb94c738335773a0a33e5f608cca09a76f2675894981fc0af6c810`。本地重新打包时产物时间戳可能改变，文件摘要以各自构建的报告为准。

[运行方法](../../docs/agent/胡成溯-接入与演示.md) · [规格](spec.md) · [设计](plan.md) · [任务](tasks.md)
