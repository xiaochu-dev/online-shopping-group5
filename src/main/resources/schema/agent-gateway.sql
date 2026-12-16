-- 胡成溯 · 仅保存请求摘要与成功响应。交易写入与重放记录同一事务。
-- request_key 旧记录为 UUID，新记录为 v2:资源路径摘要:UUID。兼容原表，保留历史成功响应。
CREATE TABLE IF NOT EXISTS agent_replay (
    request_key TEXT PRIMARY KEY,
    fingerprint TEXT NOT NULL,
    http_status INTEGER NOT NULL,
    response_body BLOB NOT NULL,
    created_at INTEGER NOT NULL
);
