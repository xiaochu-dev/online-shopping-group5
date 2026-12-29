# 第 5 组在线购物系统 · 登录弹窗初次加载与关闭修复

**iter6-v1.5 · 2026 年 12 月 29 日**

[下载发布包](https://github.com/xiaochu-dev/online-shopping-group5/releases/tag/iter6-v1.5) · [上一版居中登录弹窗说明](iter6-v1.4.md)

## 修复的问题

| 现象 | 根因 | 修复 |
| --- | --- | --- |
| 刚打开商城页面（尚未点击任何入口）就自动出现弹窗，只显示标题、「买家登录 / 卖家登录」与「还没有账号？注册买家账号」，没有用户名、密码输入框 | `.auth-layer` 自身写了 `display: grid`，作者样式覆盖了浏览器默认的 `[hidden] { display: none }`；层内的表单仍被 `.auth-layer [hidden] { display: none !important }` 隐藏，于是出现「空壳弹窗」 | `auth-modal.css` 增加 `.auth-layer[hidden] { display: none !important }`，关闭态由显式规则压回 `display: none` |
| 点击右上角 × 无法关闭弹窗 | 同上，`modal.hidden = true` 也压不过 `.auth-layer { display: grid }`；且未通过入口打开时脚本 `state.open` 为 `false`，`closeModal()` 直接提前返回 | 随上一条一起消除；同时把 `closeModal()` 的守卫改为 `if (!state.open && modal.hidden) return;`，状态与 DOM 不同步时也能收起 |

空壳弹窗里的「卖家登录」「注册买家账号」切换之所以能出现表单，是因为 `switchView()` 不检查 `state.open`，也侧面印证了图层可见性与脚本状态不一致。

## 变更文件

- `src/main/resources/static/css/auth-modal.css`：新增 `.auth-layer[hidden]` 隐藏规则，并注释说明原因。
- `src/main/resources/static/js/auth-modal.js`：`closeModal()` 双重判定，避免状态不同步时关闭无效。
- `src/main/resources/templates/portal/fragments.html`：`auth-modal.css`、`auth-modal.js` 缓存版本 `v=1.0` → `v=1.1`。
- `src/test/java/com/group5/shop/AuthModalTest.java`：资源版本断言同步 `v=1.1`；新增回归 `hiddenTopLayerIsHiddenByExplicitRuleNotOverriddenByItsOwnDisplay`，校验 CSS 中 `.auth-layer[hidden]` 必须带 `display: none !important`。
- `docs/agent/iter6-v1.5.md`、`README.md`：版本与说明。

未改后端接口、登录逻辑、会话隔离、数据库或其他页面；无新增依赖。

## 验证

- 全量 `.\mvnw.cmd -B -o clean verify`（JDK 17.0.20.1、Maven 3.9.9）：**33 个测试类、290 项通过，失败 0、错误 0、跳过 0**（上版 289 项 + 新增 1 项回归）。
- **真实浏览器验收**（无头 Microsoft Edge + CDP，独立 JAR + 临时 SQLite，`F:\ClaudeData\work\auth-modal-debug2\cdp-check.mjs`，截图同目录）：
  - 初次加载：`#auth-modal` 保持 `hidden` 且计算样式 `display: none`，无表单位于视口内（页面干净，无遮罩）；
  - 点击顶栏「登录/注册」：弹窗打开，买家登录的用户名、密码输入框可见（286×42、245×42）且聚焦用户名；
  - 切换卖家登录 / 验证码登录 / 注册视图：仅对应表单可见；
  - 点击 ×、按 Esc、点击遮罩：三种方式均使弹窗 `hidden` 且 `display: none`，关闭后背景 `inert` 已解除、焦点归还入口按钮；
  - 截图：`01-initial.png`、`02-open-buyer.png`、`03-seller.png`、`04-closed-by-x.png`、`05-phone.png`、`06-register.png`。
- 修复前同一独立 JAR 用无头 Edge 截图 `F:\ClaudeData\work\auth-modal-debug\before.png` 复现出与反馈截图完全一致的空壳弹窗；修复后同一检查全部正常。
- 未在生产环境执行注册、登录、验证码、下单等写入操作；未调用付费模型。
