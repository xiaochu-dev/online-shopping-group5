# 第 5 组在线购物系统 · 顶栏直购 UI

**iter6-v1.3 · 2026 年 12 月 29 日**

[下载发布包](https://github.com/xiaochu-dev/online-shopping-group5/releases/tag/iter6-v1.3) · [上一版登录与注册说明](iter6-v1.2.md)

## 本次改版

首页从纵向搜索表单改为方案二「顶栏直购」两行头部：

| 区域 | 展示与行为 |
| --- | --- |
| 第一行 | 左侧品牌回首页；中间圆角搜索框（回车/搜索按钮/清空）；右侧保留原「登录/注册」紧凑入口，已登录显示账号、退出与卖家登录 |
| 第二行 | 全部商品、购物车、我的收藏、我的订单、物流查询、收货地址、我的售后；当前页绿色文字与短下划线 |
| 内容区 | 全部商品、真实在售商品数与分类数；横向分类胶囊与全部分类/子分类下拉；默认排序、价格从低到高、价格从高到低 |
| 商品卡 | 4:3 圆角图、右上角收藏爱心、分类与库存、两位小数价格、在售/无货状态、加购按钮；不使用固定商品、销量或评分 |

- 配色采用暖白 `#FAF9F6`、白色表面 `#FFFFFF`、品牌绿 `#3AA776`、深绿 `#18774E`、主文字 `#1F2421`、辅助文字 `#68706B`、浅边线 `#EAE6DE`、价格橙红 `#C44C28`；使用 PingFang SC / 微软雅黑 / 系统字体。
- 内容区最大宽度 1240px、左右留白 24px；桌面 3 列、宽屏（≥1400px）4 列、手机 2 列；手机端长导航收进菜单，搜索框独占一行。
- 所有商品名称、价格、库存、分类、图片与收藏状态来自真实业务数据；搜索、分类、排序、分页条件互相保留，筛选变化回到第 1 页。
- 排序时按固定白名单在完整筛选结果上先排序再分页；同价按发布时间倒序、id 倒序稳定排序；默认排序保持原有 `published_at DESC, id DESC`。非法排序参数回落到默认排序。
- 首页收藏状态按当前买家一次查询回显；未登录点击收藏或加购走原有买家登录与站内回跳。
- 商品详情、购物车、收藏、订单、支付、物流、地址、售后、个人中心及卖家商品/订单/发货/售后管理统一换肤；购物车增加选中金额汇总，随勾选实时更新。
- **登录、注册页面与账号逻辑未改动**：`buyer/login.html`、`buyer/register.html`、`auth/login.html`、`account.css`、`account.js`、买家/卖家认证控制器、会话隔离与回跳白名单均保持原样；`storefront.css` 全部规则限定在 `body:not(.account-page)` 与商城新组件下。

## 实现要点

- 新增 `static/css/storefront.css`、`static/js/storefront.js`（原生 JS，无外部图片或 CDN），沿用原 `style.css` 与 `account.css`，未整体替换。
- `portal/fragments.html` 的 `buyerTopbar` 对 `account` 继续输出原登录/注册紧凑顶栏；其他买家页面使用两行「顶栏直购」头部。
- `PortalService` 新增可选排序参数（`default` / `price_asc` / `price_desc`，非白名单回落 `default`）与在售商品计数；`PortalController` 批量读取当前买家收藏 id。
- `FavoriteController` 与 `CartController` 新增可选的站内 `redirect` 参数：携带时操作后回到原筛选页，未携带时保持原有 `/my/favorites`、`/products/{id}` 重定向。原测试断言保持通过。
- `application.yml` 将 Servlet 会话跟踪限定为 Cookie，避免首次产生操作结果会话时容器把 `;SHOP_SESSION=...` 拼进跳转地址。

## 构建与运行

使用 JDK 17、Maven 3.9.9；数据库、上传目录、8080 端口、`run.bat` 不变。

~~~powershell
.\mvnw.cmd -B clean verify
.\run.bat
~~~

本机访问 `http://127.0.0.1:8080/`。仅下载发布 JAR 时可在空目录运行：

~~~powershell
java -jar online-shopping-group5.jar --server.address=127.0.0.1 --server.port=8080
~~~

## 本地验收

- JDK 17 + Maven 3.9.9 执行 `.\mvnw.cmd -B clean verify`：**32 个测试类、276 项通过，失败 0、错误 0、跳过 0**（上一版 31 个测试类、269 项；新增 `StorefrontUiTest` 7 项）。
- `.\verify-agent.bat -NoOpen`：离线接口检查 **11 项通过**，不调用付费模型。
- 独立随机端口 JAR + 临时 SQLite 库 HTTP/DOM 验收：空库首页、两行顶栏、搜索/分类/排序、搜索保留排序、跨页价格排序、非法排序回落、注册/登录、收藏回显与回跳、首页加购回跳、购物车选中金额、详情页购买操作、登录/注册页隔离、静态资源均通过。
- 未使用浏览器、未截图、未做逐像素视觉验收；响应式通过 CSS 断点（≥1400 / ≤900 / ≤520 / ≤360）与真实页面结构检查覆盖，未在浏览器中实际缩放核对。未调用真实模型，未在生产环境写入测试数据。

## 关键文件

新增：`static/css/storefront.css`、`static/js/storefront.js`、`test/StorefrontUiTest.java`

修改：`portal/fragments.html`、`portal/product-list.html`、`portal/product-detail.html`、`cart/list.html`、`fragments/layout.html`、`product/fragments.html`、`PortalController.java`、`PortalService.java`、`FavoriteController.java`、`FavoriteService.java`、`CartController.java`、`application.yml`、`README.md`
