package com.group5.shop.agent.gateway;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** 当前部署为单实例 SQLite。按键分段串行；问答等待模型时不占用商城唯一的数据库连接。 */
@Component
final class AgentReplay {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Object[] locks = Stream.generate(Object::new).limit(256).toArray();

    AgentReplay(JdbcTemplate db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    record Reply(int status, byte[] body, boolean replayed) {}

    Reply run(String uuid, String pathHash, String fingerprint, boolean chat, Supplier<Reply> action) {
        // 本商城为单商户。路径含资源编号，不能让问答、建车、取消、结算共享一份缓存。
        String scopedKey = "v2:" + pathHash + ":" + uuid;
        synchronized (locks[Math.floorMod(scopedKey.hashCode(), locks.length)]) {
            if (chat) return once(scopedKey, uuid, fingerprint, action);
            return tx.execute(status -> {
                Reply reply = once(scopedKey, uuid, fingerprint, action);
                // MVC 可能已将业务异常翻译为 HTTP 错误，这时也必须撤销业务写入。
                if (reply.status() >= 400) status.setRollbackOnly();
                return reply;
            });
        }
    }

    private Reply once(String key, String legacyKey, String fingerprint, Supplier<Reply> action) {
        // 老库只存了 UUID 和不可逆的指纹。先读新键，旧键仅允许精确命中，绝不重做未知写入。
        var rows = db.query("""
                SELECT fingerprint, http_status, response_body FROM agent_replay
                 WHERE request_key IN (?, ?)
                 ORDER BY CASE WHEN request_key=? THEN 0 ELSE 1 END LIMIT 1
                """,
                (rs, row) -> {
                    if (!fingerprint.equals(rs.getString(1))) {
                        throw new AgentFailure(409, "IDEMPOTENCY_KEY_REUSED",
                                "该请求键对应的请求内容不一致，请更换请求键", "Idempotency-Key");
                    }
                    return new Reply(rs.getInt(2), rs.getBytes(3), true);
                }, key, legacyKey, key);
        if (!rows.isEmpty()) return rows.get(0);
        Reply result = action.get();
        if (result.status() >= 200 && result.status() < 300) {
            db.update("INSERT INTO agent_replay(request_key,fingerprint,http_status,response_body,created_at) VALUES(?,?,?,?,?)",
                    key, fingerprint, result.status(), result.body(), System.currentTimeMillis());
        }
        return result;
    }
}
