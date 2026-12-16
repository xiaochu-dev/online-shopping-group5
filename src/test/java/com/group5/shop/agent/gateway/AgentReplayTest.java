package com.group5.shop.agent.gateway;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/** 与应用相同的单连接 SQLite，测试文件仅在本次用例内存在。 */
class AgentReplayTest {
    @TempDir Path directory;

    private HikariDataSource open() {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("replay.db").toAbsolutePath());
        config.setMaximumPoolSize(1);
        config.setConnectionTimeout(1500);
        var pool = new HikariDataSource(config);
        new ResourceDatabasePopulator(new ClassPathResource("schema/agent-gateway.sql")).execute(pool);
        return pool;
    }

    private static AgentReplay gateway(HikariDataSource pool) {
        return new AgentReplay(new JdbcTemplate(pool),
                new TransactionTemplate(new DataSourceTransactionManager(pool)));
    }

    private static AgentReplay.Reply reply(int status, String text) {
        return new AgentReplay.Reply(status, text.getBytes(StandardCharsets.UTF_8), false);
    }

    @Test void twoIndependentResultsPersistAfterReopeningDatabase() {
        String id = UUID.randomUUID().toString();
        try (var pool = open()) {
            var before = gateway(pool);
            before.run(id, "cart", "a", false, () -> reply(201, "购物车"));
            before.run(id, "complete", "b", false, () -> reply(200, "原订单"));
        }
        try (var pool = open()) {
            var after = gateway(pool);
            var cart = after.run(id, "cart", "a", false, () -> fail("不应再次建车"));
            var order = after.run(id, "complete", "b", false, () -> fail("不应再次生成订单"));
            assertThat(cart.replayed()).isTrue();
            assertThat(cart.status()).isEqualTo(201);
            assertThat(new String(cart.body(), StandardCharsets.UTF_8)).isEqualTo("购物车");
            assertThat(order.replayed()).isTrue();
            assertThat(order.status()).isEqualTo(200);
            assertThat(new String(order.body(), StandardCharsets.UTF_8)).isEqualTo("原订单");
            assertThat(new JdbcTemplate(pool).queryForObject("SELECT count(*) FROM agent_replay", Integer.class))
                    .isEqualTo(2);
        }
    }

    @Test void waitingForModelLeavesSingleSqliteConnectionAvailableForCheckout() throws Exception {
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try (var pool = open()) {
            var replay = gateway(pool);
            var pending = executor.submit(() -> replay.run("same-key", "chat", "ask", true, () -> {
                ready.countDown();
                try {
                    if (!release.await(6, TimeUnit.SECONDS)) fail("问答等待期间，结算不能被阻塞");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return reply(200, "咨询结果");
            }));
            try {
                assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
                var result = replay.run("same-key", "checkout", "buy", false, () -> reply(201, "已创建"));
                assertThat(result.status()).isEqualTo(201);
                assertThat(pending.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            assertThat(pending.get(3, TimeUnit.SECONDS).status()).isEqualTo(200);
        } finally {
            executor.shutdownNow();
        }
    }
}
