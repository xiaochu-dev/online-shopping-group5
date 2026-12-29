# 第 5 组商城 · 第 6 次迭代最终交付

**版本 `iter6-v1.1` · 2026 年 12 月 29 日**

[下载发布包](https://github.com/xiaochu-dev/online-shopping-group5/releases/tag/iter6-v1.1) · [查看版本源码](https://github.com/xiaochu-dev/online-shopping-group5/tree/iter6-v1.1) · [小组验收记录](https://github.com/xiaochu-dev/online-shopping-group5/wiki/第5次成果验收)

## 这次改了什么

本版包含 Agent+ 四阶段接入、购物车手机号、结算时按手机号关联买家和网页端登录功能。公网部署与本版采用同一份应用代码。第 5 次成果验收提交时的版本 `iter6-v1.0` 及当时的测试、录屏作为历史记录保留。

- 买家可以继续用用户名和密码登录。网页验证码仅供一个预留的课程演示账号使用。网页和接口在发码、校验时都限制号码，验证码使用后失效。
- 普通注册不能占用预留号码。演示登录不会关联到仅用户名或仅联系电话相同的普通账号。
- 登录页固定显示专用号码并提示账号共享。个人中心也会提示演示用户保护个人资料。

## 怎样演示

1. 在商城买家登录页选择「手机号验证码登录」。使用页面已填好的测试号 `10000050006`，点击「获取验证码」，用本页显示的验证码登录。演示数据请全部虚构。
2. 演示智能体订单时，请在平台下单和网页登录两处使用同一专用测试号。已有普通买家使用原账号密码。
3. 本版没有接入真实短信。普通新号码在平台自动建号后，网页演示验证码无法用于该账号的首次登录。请勿将普通买家的信息填入演示账号，也不要为演示向任意手机号开放网页回显。

## 本地构建与运行

需要 JDK 17 和 Maven 3.9.9，仓库带 Maven Wrapper。首次使用需要联网拉取依赖。Windows 下在项目根目录运行下列命令。请使用独立目录和样例数据。

~~~powershell
.\mvnw.cmd -B clean verify
.\run.bat
~~~

启动后访问 [本机商城](http://127.0.0.1:8080/)。已有旧构建时先执行上面的构建步骤，避免直接启动旧包。只下载发布包的同学可以在独立目录里用 JDK 17 启动。

~~~powershell
java -jar online-shopping-group5.jar --server.address=127.0.0.1 --server.port=8080
~~~

容器版使用同一版本标签。运行时自行保管数据和上传目录，生产配置和密钥不随发布包提供。

~~~text
docker pull ghcr.io/xiaochu-dev/online-shopping-group5:iter6-v1.1
docker run --rm -p 127.0.0.1:8080:8080 -v group5-demo-data:/app/data -v group5-demo-uploads:/app/uploads ghcr.io/xiaochu-dev/online-shopping-group5:iter6-v1.1
~~~

智能体入口另需配置商城接入凭据、商城对外根地址和模型访问凭据。配置及手动验证步骤见[接入与演示](胡成溯-接入与演示.md)。用环境变量或受保护的运行环境注入，不在仓库或录屏中展示凭据。

## 回归证据

| 检查 | 方法和结果 |
|---|---|
| 全量构建 | Windows、JDK 17.0.20.1、Maven 3.9.9。执行 `clean verify`，30 个测试类，261 项通过，0 失败、0 错误、0 跳过 |
| 演示账号边界 | [PublicDemoAccessTest](../../src/test/java/com/group5/shop/PublicDemoAccessTest.java) 的 4 项用例覆盖普通号码拒绝、验证码核销、普通账号登录、注册冲突及页面提示，已计入 261 项 |
| 下单到网页 | [BuyerPhoneLoginTest](../../src/test/java/com/group5/shop/BuyerPhoneLoginTest.java) 使用隔离数据库和测试名单，验证手机号关联、登录回跳到支付页及设密。测试名单不带入公网 |
| 旧库兼容 | 带有一条旧购物车记录的临时 SQLite 库连续启动两次，原记录保留，手机号列只出现一次，完整性检查通过 |
| 离线接口 | 运行 `.\verify-agent.bat -NoOpen`，11 项通过，覆盖发现、鉴权、版本、加购、结算和重复请求等。使用隔离库，未调用付费模型 |
| 公网一致性 | 已核对服务器运行包、进程和监听，外部 HTTPS 校验证书并访问买家登录页返回 200。重新构建的 JAR 与发布包解压后 422 个文件逐个计算 SHA-256，全部一致 |

以上检查不合并计数。老师平台登记、早期下单录屏与真实模型问答分别见[课程验收页](https://github.com/sebestp/coursewise/wiki/第5组-·-成果验收)、[小组验收页](https://github.com/xiaochu-dev/online-shopping-group5/wiki/第5次成果验收)和[历史问答测试](../../specs/iter6-agent-hcs/verification.md)。此次未从老师平台重新下单，未产生公网订单。

## 发布包校验

发布页中的 `online-shopping-group5.jar` 与公网运行包逐字节相同。SHA-256 如下。

~~~text
0FC46BCF215148A9F84E5B0DAE3B981D93BC72088EEE0C4F514A0C659D77F493
~~~

Windows 可用 `Get-FileHash .\online-shopping-group5.jar -Algorithm SHA256` 核对下载件。自行编译时，归档时间戳会导致整包摘要变化，不能仅凭整包摘要判断源代码是否一致。
