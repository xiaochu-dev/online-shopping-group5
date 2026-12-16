package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** JDK 17 中仅设置请求超时不足以限制响应头到达后的慢正文。 */
class ModelDeadlineTest {
    @Test void responseBodyMustAlsoFitInTheTimeBudget() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext("/model", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                var out = exchange.getResponseBody();
                out.write('{');
                out.flush();
                started.countDown();
                try {
                    release.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                out.write("\"choices\":[{\"message\":{\"content\":\"来迟了\"}}]}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/model");
            var client = new DeepSeekClient(new ObjectMapper(), "stub", "test", url, Duration.ofMillis(650));
            assertThatThrownBy(() -> client.answer(null,List.of(),"通用问题"))
                    .isInstanceOfSatisfying(AgentFailure.class, ex -> {
                        assertThat(ex.status).isEqualTo(504);
                        assertThat(ex.error.code()).isEqualTo("MODEL_TIMEOUT");
                    });
            assertThat(started.getCount()).as("已收到响应头和首个字节").isZero();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
