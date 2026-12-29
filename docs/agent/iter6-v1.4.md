# 第 5 组在线购物系统 · 居中登录/注册弹窗

**iter6-v1.4 · 2026 年 12 月 29 日**

[下载发布包](https://github.com/xiaochu-dev/online-shopping-group5/releases/tag/iter6-v1.4) · [上一版顶栏直购说明](iter6-v1.3.md)

## 本次改版

沿用已上线的「顶栏直购」两行导航、商品卡、搜索与筛选，只改造账号入口、登录注册界面与必要交互；原账号体系、业务规则、会话隔离和站内回跳限制保持不变。

| 区域 | 展示与行为 |
| --- | --- |
| 打开方式 | 首页、商品详情等商城页面点击右上角「登录/注册」、详情「登录后购买」、游客收藏/加购，或已登录买家的「卖家登录」入口；不跳页、不刷新、不改地址与浏览历史 |
| 遮罩与面板 | 独立顶层全屏遮罩：深绿灰半透明 `rgb(21 38 31 / .32)` + 约 `1.2px` 背景模糊；白色面板宽约 408px、圆角 22px、左右内边距 32px、柔和阴影；顶部居中浅薄荷绿购物袋标志与「第5组商城」，右上角浅灰圆形 × |
| 身份选项 | 买家登录 / 卖家登录两个等宽选项，线性用户与店铺图标；选中项深绿文字与短绿色下划线 |
| 表单与配色 | 暖白 `#FAF9F6`、白 `#FFFFFF`、深绿 `#18774E`、品牌绿 `#3AA776`、主文字 `#1F2421`、辅助 `#68706B`、边线 `#EAE6DE`；输入框暖白底、高约 46px、圆角 12px、左侧图标、聚焦绿边；密码右侧显示/隐藏；主按钮深绿胶囊高约 46px |
| 买家密码登录 | 「用户名」「密码」「登录」；密码标签右侧「验证码登录」；底部「还没有账号？注册买家账号」 |
| 验证码模式 | 保留原有专用测试号码（弹窗内脱敏显示 `100 **** 0006`，实际值仍由服务端配置提供）、6 位验证码、「获取验证码」「密码登录」；仅该模式说明课程演示、不发短信；其他号码仍由原服务端拒绝，未新增演示账号、默认密码或一键登录 |
| 卖家登录 | 只显示「卖家用户名」「密码」「登录卖家后台」；切换后、登录失败后与直达 `/login` 均不出现买家注册、手机号或验证码入口 |
| 买家注册 | 同弹窗切换，标题改「买家注册」并隐藏身份选项；字段：用户名、联系电话、密码、确认密码、默认交易地点（选填）；底部「注册买家账号」「已有买家账号？返回登录」。成功回到弹窗内买家密码登录并显示成功提示，保留原目标页面，**不自动登录**；失败保留非敏感输入，密码与验证码不回填 |
| 关闭与无障碍 | ×、Esc、点遮罩空白处均可关闭；打开时锁定背景滚动、背景 `inert`，对话框 `role=dialog` `aria-modal=true` 与可访问名称，键盘焦点留在弹窗内并在关闭后还给触发按钮；切换身份与关闭时清除密码、验证码和错误提示；移动端左右留白 12–14px，矮屏/软键盘时弹窗内部滚动 |
| 登录成功 | 买家通过服务端会话更新当前页：重新取得当前 URL 的服务端 HTML，局部替换顶栏账号区、收藏状态以及详情页购买/加购区；停留在当前页面，保留筛选、搜索词、分页、输入与滚动位置，不重放登录前的 POST。主动访问受保护页面时延续原安全目标，卖家认证后才进入原卖家后台（默认 `/admin`） |
| 直达路径 | `GET /buyer/login`、`/buyer/register`、`/login` 使用同风格独立卡片（无旧蓝色大图、左右分栏与全页欢迎语）；无脚本访问仍按原 HTML 表单和重定向工作 |

## 实现要点

- 新增共享表单片段 `templates/fragments/auth-forms.html`（密码登录、验证码、注册）与独立顶层弹窗 `templates/fragments/auth-modal.html`，弹窗在 12 个买家页面各引入一次；登录/注册直达卡片 `templates/fragments/account.html` 复用同一表单片段，表单字段 `name`、POST 路径与参数不变。
- 新增 `static/css/auth-modal.css` 与 `static/js/auth-modal.js`（原生 JavaScript，无新框架或外部 CDN）；`portal/fragments.html` 统一引入并更新资源版本（`storefront.js` 升至 `v=1.1`，`auth-modal.*` 为 `v=1.0`）。
- 弹窗请求通过显式请求头 `X-Auth-Modal: 1` 区分：原 POST 路径增加 JSON 分支，成功必须 `ok=true` 且带回安全目标；普通表单与无脚本访问仍走原 HTML 视图/重定向。JSON 响应 `Cache-Control: no-store`，不回显密码或验证码。
- 复用原 `BuyerAuthService`、`AuthService`、`BuyerPhoneCodeService`、`BuyerSessionCookie` 与 `SessionKeys`：保留 `BUYER_SESSION` 与 `SHOP_SESSION` 隔离、卖家登录会话 ID 轮换，以及买家/卖家各自的站内回跳白名单；卖家目标只接受 `/admin` 后台路径，买家的商品地址不会被当作卖家后台目标。
- `AuthModelAdvice` 统一向页面模型提供 `demoPhone`（原 `BuyerPhoneCodeService` 配置中可用的专用号码），不新增发码权限；验证码 JSON 分支直接复用。
- 前端处理提交中禁用按钮/单次请求、切换或关闭后忽略迟到响应、AbortController 取消在途请求、网络异常提示；不把密码、验证码或会话值写入 URL、`localStorage`、`sessionStorage` 或日志。
- 未改 `run.bat`、端口、数据库结构、支付、订单、物流、智能体及其他无关逻辑。

## 迭代与验收

- 起点：`iter6` 的 `48d583a`（iter6-v1.3）。
- 全量 `.\mvnw.cmd -B -o clean verify`（JDK 17.0.20.1、Maven 3.9.9）：**33 个测试类、289 项通过，失败 0、错误 0、跳过 0**（上版 32 类 / 276 项；新增 `AuthModalTest` 13 项）。
- `.\verify-agent.bat -NoOpen`：智能体离线接口检查 **11 项通过**，不调用付费模型。
- 独立随机端口 JAR + 临时 SQLite 库 + 可执行 JavaScript 的本地 jsdom 验收：10 组场景通过，覆盖首次不弹窗、打开/三种关闭/焦点循环/密码显隐、筛选与搜索词保留、卖家视图隔离与失败保留、验证码真实 JSON 流程、注册失败与成功回登录、不自动登录、登录后服务端局部更新与不重放、详情页入口、重复提交与迟到响应、关闭后迟到响应、网络异常、三条直达卡片、买卖家会话共存。
- 静态资源通过 HTTP 返回且与构建源 SHA-256 一致；CSS 尺寸、配色、遮罩模糊及 `320 / 390 / 768 / 1024 / 1440` 对应断点规则已检查。
- **未做真实浏览器视觉、像素比对或实际缩放检查**；DOM 验收使用 jsdom，不代替视觉验收。生产环境未写入测试数据或凭据。

## 关键文件

新增：`templates/fragments/auth-forms.html`、`templates/fragments/auth-modal.html`、`static/css/auth-modal.css`、`static/js/auth-modal.js`、`AuthModelAdvice.java`、`test/AuthModalTest.java`

修改：`templates/fragments/account.html`、`templates/portal/fragments.html`、`templates/fragments/layout.html`、`templates/portal/product-list.html`、12 个买家页面（各引入一次弹窗片段）、`portal/product-detail.html`、`static/js/storefront.js`、`BuyerAuthController.java`、`AuthController.java`、`BuyerPhoneCodeService.java`、`AccountEntryTest.java`、`StorefrontUiTest.java`、`README.md`
