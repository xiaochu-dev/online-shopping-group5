-- 黄程宇 6-02。整车与 Web 单行购物车分开，不引用买家账号、不锁库存。
CREATE TABLE IF NOT EXISTS agent_cart (
    id TEXT PRIMARY KEY,
    buyer_id TEXT,
    buyer_name TEXT,
    buyer_email TEXT,
    buyer_phone TEXT,
    expires_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_agent_cart_expiry ON agent_cart(expires_at);

CREATE TABLE IF NOT EXISTS agent_cart_line (
    cart_id TEXT NOT NULL REFERENCES agent_cart(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    product_id TEXT NOT NULL,
    name TEXT NOT NULL,
    unit_amount INTEGER NOT NULL CHECK(unit_amount > 0),
    quantity INTEGER NOT NULL CHECK(quantity > 0),
    PRIMARY KEY(cart_id, product_id),
    UNIQUE(cart_id, position)
);
