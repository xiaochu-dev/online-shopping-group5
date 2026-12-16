-- ==========================================================================
-- 09-agent-checkout.sql　智能体结算（owner：周到　第 6 次迭代 6-03 / 6-04）
-- --------------------------------------------------------------------------
-- 对应《智能体接入协议》第 4 节 checkout session 与第 5 节状态机：
--   in_progress ──complete──▶ completed（生成订单，订单仍是待支付，回 Web 付钱）
--        └──────cancel──────▶ canceled
--
-- 三张表：
--   agent_buyer_binding    平台 buyer.id ↔ 本地 buyer.id 的绑定（12-13 旧方案；12-15 补充澄清改为手机号
--                          隐形注册后，结算链路不再查它，表和认领页保留可用）
--   agent_checkout_session 结算会话头：状态、金额、幂等键、订单关联（buyer_id 创建时占 0，完成时回写真实账号）
--   agent_checkout_line    会话明细：商品、数量、**创建/修改时**的单价快照
--
-- 为什么金额存分而不是元：协议第 0 节要求整数最小单位，全程用 long，不出现浮点。
-- 为什么会话不引用 cart（购物车）：协议 4.1 的请求体里没有 cart_id，智能体直接把
--   line_items 传进来；购物车是「逛」，结算是「定稿」，两张表互不依赖。
-- ==========================================================================

-- --------------------------------------------------------------------------
-- 平台买家 ↔ 本地账号绑定
-- --------------------------------------------------------------------------
-- 协议里 complete 只带 buyer:{id,name}，没有商城的登录态，所以「这笔单记在谁名下」
-- 12-13 曾定为：下单前先查这张表；查不到就拒绝下单（400 BUYER_NOT_BOUND），并回一个绑定页地址。
-- 【12-16 更新】12-15 补充澄清改为按 buyer.phone 匹配商城账号、未注册自动建号（见 BuyerIdentityService），
-- 订单归属不再查这张表；本表与 /agent/bind 认领页仅保留可用，不再返回 BUYER_NOT_BOUND。
CREATE TABLE IF NOT EXISTS agent_buyer_binding
(
    platform_buyer_id TEXT    PRIMARY KEY,           -- 平台侧 buyer.id，字符串
    buyer_id          INTEGER NOT NULL,              -- 逻辑外键 → buyer(id)
    note              TEXT    NOT NULL DEFAULT '',   -- 绑定时留的备注（谁绑的、渠道）
    created_at        INTEGER NOT NULL,              -- 毫秒时间戳
    updated_at        INTEGER NOT NULL
);

-- 一个商城账号理论可以对应多个平台 id（换设备/换平台账号），但反查用得少，留索引即可
CREATE INDEX IF NOT EXISTS idx_agent_binding_buyer ON agent_buyer_binding (buyer_id);

-- --------------------------------------------------------------------------
-- 结算会话头
-- --------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_checkout_session
(
    id                  TEXT    PRIMARY KEY,         -- 对外 id，形如 cs_20261213_ab12cd
    platform_buyer_id   TEXT    NOT NULL,            -- 平台 buyer.id，创建时定下，之后不可改
    platform_buyer_name TEXT    NOT NULL DEFAULT '', -- 平台传来的 name，仅作展示
    buyer_id            INTEGER NOT NULL,            -- 绑定的本地买家；创建时解析完成
    currency            TEXT    NOT NULL DEFAULT 'CNY',
    status              TEXT    NOT NULL
        CHECK (status IN ('in_progress', 'completed', 'canceled')),
    total_cents         INTEGER NOT NULL DEFAULT 0,  -- 每次响应都按当前明细重算后回写
    -- 三个幂等键分别记：创建、完成、取消。同一个键重放要回原响应，换键再提交要拦住
    create_key          TEXT,
    create_hash         TEXT,                        -- 创建请求体的指纹，防「同键不同请求」误用旧结果
    complete_key        TEXT,
    cancel_key          TEXT,
    -- 订单关联：complete 成功后写入，唯一索引兜底「一个会话最多一张订单」
    order_id            INTEGER,
    order_no            TEXT,
    created_at          INTEGER NOT NULL,
    updated_at          INTEGER NOT NULL,
    expires_at          INTEGER,                     -- 过期后按「不存在」处理（404）
    completed_at        INTEGER,
    canceled_at         INTEGER
);

-- 同键只允许建一个会话：重复 POST 走唯一约束冲突，直接回原会话
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_checkout_create_key
    ON agent_checkout_session (create_key);

-- 一个会话只能落一张订单。并发提交、换键提交都靠这条约束 + 状态条件更新兜住
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_checkout_order
    ON agent_checkout_session (order_id);

-- 「某平台的会话列表」按时间倒序，排查问题用
CREATE INDEX IF NOT EXISTS idx_agent_checkout_buyer
    ON agent_checkout_session (platform_buyer_id, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_agent_checkout_status
    ON agent_checkout_session (status, updated_at DESC);

-- --------------------------------------------------------------------------
-- 结算会话明细
-- --------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS agent_checkout_line
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id       TEXT    NOT NULL,               -- 逻辑外键 → agent_checkout_session(id)
    product_id       INTEGER NOT NULL,               -- 逻辑外键 → product(id)
    product_name     TEXT    NOT NULL DEFAULT '',    -- 会话创建时的商品名快照
    quantity         INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_cents INTEGER NOT NULL CHECK (unit_price_cents >= 0),  -- 会话创建/修改时的单价快照
    created_at       INTEGER NOT NULL
);

-- 同一会话里同一商品只留一行（数量合并）。改数量走「先删后插」，不在这里做累加
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_checkout_line
    ON agent_checkout_line (session_id, product_id);
