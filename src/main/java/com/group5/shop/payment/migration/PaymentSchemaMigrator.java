package com.group5.shop.payment.migration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * {@code payment} 表迁移器（迭代 5 · C.1）。
 *
 * <p>挑战需求 C.1 给支付单加了 {@code channel}（支付渠道）。建表脚本是
 * {@code CREATE TABLE IF NOT EXISTS}，对已经存在的库不会补列，所以这里单独探测一次：
 * 缺列就 {@code ALTER TABLE ... ADD COLUMN}，已有则什么都不做。</p>
 *
 * <p><b>为什么不重建表</b>：{@code payment} 只有增加一列，没有改类型、没有改约束，
 * {@code ADD COLUMN} 就够了；重建会牵动 {@code uq_payment_intent} 唯一索引与存量流水，
 * 收益不值这个风险。</p>
 *
 * <p><b>存量行</b>的 {@code channel} 留 NULL——那批支付单产生时还没有渠道这个概念，
 * 编一个渠道填进去等于伪造数据。页面用「未选择」展示。</p>
 *
 * @author 周到（迭代 5 · C.1）
 */
@Component
@Order(30)
public class PaymentSchemaMigrator implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PaymentSchemaMigrator.class);

    private static final String TABLE = "payment";

    private static final String COLUMN = "channel";

    private final JdbcTemplate jdbc;

    public PaymentSchemaMigrator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!tableExists()) {
            log.warn("未找到 payment 表，跳过结构迁移；请确认 schema/04-payment.sql 已正确执行");
            return;
        }
        if (columnExists()) {
            return;
        }
        jdbc.execute("ALTER TABLE " + TABLE + " ADD COLUMN " + COLUMN + " TEXT");
        log.info("payment 表已补列 {}.{}（C.1 支付渠道），存量流水的渠道为空", TABLE, COLUMN);
    }

    private boolean tableExists() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
                Integer.class, TABLE);
        return count != null && count > 0;
    }

    private boolean columnExists() {
        List<Map<String, Object>> columns = jdbc.queryForList("PRAGMA table_info(" + TABLE + ")");
        for (Map<String, Object> row : columns) {
            Object name = row.get("name");
            if (name != null && COLUMN.equalsIgnoreCase(name.toString())) {
                return true;
            }
        }
        return false;
    }
}
