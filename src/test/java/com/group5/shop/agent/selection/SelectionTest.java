package com.group5.shop.agent.selection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group5.shop.agent.checkout.port.ProductSnapshotPort;
import com.group5.shop.agent.gateway.AgentCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:sqlite::memory:", "agent.api-key=selection-test",
        "agent.public-base-url=https://shop.example.org/", "shop.agent.public-base-url=https://shop.example.org/"})
@AutoConfigureMockMvc
class SelectionTest {
    static final String FEED = "/api/agent/feed";
    static final String BOTH = """
            {"line_items":[{"id":"502","quantity":1},{"id":"501","quantity":1}],
             "buyer":{"id":"buyer-01","name":"顾客","email":"demo@example.org","phone":"13800001111"}}
            """;
    static final String TWO = """
            {"line_items":[{"id":"501","quantity":2,"unit_amount":1}],"totals":[{"amount":2}]}
            """;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper mapper;
    @Autowired AgentCatalog chat;
    @Autowired ProductSnapshotPort checkout;

    @BeforeEach void seed() {
        db.update("DELETE FROM agent_cart");
        db.update("DELETE FROM cart");
        db.update("DELETE FROM product_image");
        db.update("DELETE FROM product");
        db.update("""
                INSERT INTO product(id,seller_id,category_id,name,description,price_cents,stock,status,published_at,updated_at)
                VALUES(501,1,401,'保温杯 黑色','<p>颜色：黑色；容量：500ml</p>',8900,5,'on_sale',1000,2000),
                      (502,1,401,'保温杯 白色','颜色：白色；容量：350ml',6900,3,'on_sale',1000,2000),
                      (503,1,401,'冻结杯','',9000,5,'frozen',1000,2000),
                      (504,1,401,'已售罄','',9000,0,'on_sale',1000,2000)
                """);
        db.update("""
                INSERT INTO product_image(product_id,file_path,sort_no,is_primary)
                VALUES(501,'uploads/back.png',0,0),(501,'uploads/cover.jpg',1,1)
                """);
        db.update("INSERT INTO cart(buyer_id,product_id,quantity,created_at,updated_at) VALUES(1,501,3,1,1)");
    }

    static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder b) {
        return b.header("Authorization","Bearer selection-test").header("API-Version","2026-11-19");
    }

    static MockHttpServletRequestBuilder send(String path, String key, String body) {
        return auth(post(path)).header("Idempotency-Key",key).contentType("application/json").content(body);
    }

    JsonNode call(MockHttpServletRequestBuilder b, int code) throws Exception {
        var response = mvc.perform(b).andExpect(status().is(code)).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    JsonNode create() throws Exception {
        return call(send("/carts", UUID.randomUUID().toString(), BOTH), 201);
    }

    @Test void discoveryAndAuthentication() throws Exception {
        var endpoints = call(auth(get("/.well-known/acp.json")), 200).get("endpoints");
        assertThat(endpoints.path("product_feed").asText()).isEqualTo("https://shop.example.org/api/agent/feed");
        assertThat(endpoints.path("carts").asText()).isEqualTo("https://shop.example.org/carts");
        for (String path : List.of(FEED, "/api/agent/products?ids=501", "/carts/abc")) {
            assertThat(call(get(path),401).path("code").asText()).isEqualTo("UNAUTHORIZED");
        }
        call(auth(post("/carts")), 400);
        call(get(FEED).header("Authorization","Bearer selection-test"),400);
    }

    @Test void stablePagesRealVariantsAndPriceChanges() throws Exception {
        var feed = call(auth(get(FEED)),200);
        assertThat(feed.get("size").intValue()).isEqualTo(50);
        assertThat(feed.get("total").intValue()).isEqualTo(2);
        var black = feed.at("/products/1");
        assertThat(black.path("id").asText()).isEqualTo("501");
        assertThat(black.path("sku").asText()).isEqualTo("SKU-501");
        assertThat(black.path("price").asLong()).isEqualTo(8900);
        assertThat(black.path("stock").asInt()).isEqualTo(5);
        assertThat(black.path("category").asText()).isEqualTo("家居用品");
        assertThat(black.at("/attributes/颜色").asText()).isEqualTo("黑色");
        assertThat(black.at("/attributes/容量").asText()).isEqualTo("500ml");
        assertThat(black.path("created_at").asText()).isEqualTo("1970-01-01T00:00:01Z");
        assertThat(black.at("/images/0").asText()).isEqualTo("https://shop.example.org/uploads/cover.jpg");
        assertThat(black.at("/images/1").asText()).endsWith("/uploads/back.png");
        assertThat(call(auth(get(FEED+"?size=1")),200).at("/products/0/id").asText()).isEqualTo("502");
        assertThat(call(auth(get(FEED+"?page=2&size=1")),200).at("/products/0")).isEqualTo(black);
        db.update("UPDATE product SET price_cents=7900 WHERE id=501");
        db.update("UPDATE product SET status='off_shelf' WHERE id=502");
        feed = call(auth(get(FEED)),200);
        assertThat(feed.get("total").asInt()).isOne();
        assertThat(feed.at("/products/0/price").asInt()).isEqualTo(7900);
        assertThat(feed.at("/products/0/id").asText()).isEqualTo("501");
    }

    @Test void pageBoundariesAndBatchPort() throws Exception {
        var last = call(auth(get(FEED+"?page=2147483647&size=500")),200);
        assertThat(last.get("size").asInt()).isEqualTo(100);
        assertThat(last.get("products")).isEmpty();
        for (String params : List.of("?page=0","?size=-1","?page=x")) call(auth(get(FEED+params)),400);
        var rows = call(auth(get("/api/agent/products?ids=501,503,P-501,502,999")),200);
        assertThat(rows).hasSize(2);
        assertThat(rows.at("/0/id").asText()).isEqualTo("501");
        assertThat(rows.at("/1/id").asText()).isEqualTo("502");
        assertThat(chat).isInstanceOf(SelectionCatalog.class);
        assertThat(checkout).isSameAs(chat);
        assertThat(chat.read("501").priceCents()).isEqualTo(8900);
        assertThat(checkout.find(503L).orElseThrow().onSale()).isFalse();
        assertThat(checkout.find(999L)).isEmpty();
    }

    @Test void replaceThenCancelWithNoCommerceSideEffects() throws Exception {
        var created = create();
        String path = "/carts/" + created.get("id").asText();
        assertThat(created.at("/buyer/phone").asText()).isEqualTo("13800001111");
        assertThat(created.at("/totals/1/amount").asInt()).isEqualTo(15800);
        assertThat(Instant.parse(created.path("expires_at").asText())).isAfter(Instant.now());
        new ResourceDatabasePopulator(new ClassPathResource("schema/agent-selection.sql")).execute(db.getDataSource());
        assertThat(call(auth(get(path)),200)).isEqualTo(created);
        var updated = call(auth(put(path)).contentType("application/json").content(TWO),200);
        assertThat(updated.get("line_items")).hasSize(1);
        assertThat(updated.at("/line_items/0/item/id").asText()).isEqualTo("501");
        assertThat(updated.at("/line_items/0/item/unit_amount").asInt()).isEqualTo(8900);
        assertThat(updated.at("/line_items/0/quantity").asInt()).isEqualTo(2);
        assertThat(updated.at("/totals/1/amount").asInt()).isEqualTo(17800);
        assertThat(updated.get("buyer")).isEqualTo(created.get("buyer"));
        assertThat(call(auth(get(path)),200)).isEqualTo(updated);
        String cancelKey = UUID.randomUUID().toString();
        assertThat(call(send(path+"/cancel",cancelKey,""),200)).isEqualTo(updated);
        mvc.perform(send(path+"/cancel",cancelKey,"")).andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed","true"));
        assertThat(call(auth(get(path)),404).get("code").asText()).isEqualTo("CART_NOT_FOUND");
        call(send(path+"/cancel",UUID.randomUUID().toString(),""),404);
        assertThat(db.queryForList("SELECT stock FROM product ORDER BY id",Integer.class)).containsExactly(5,3,5,0);
        assertThat(db.queryForList("SELECT quantity FROM cart",Integer.class)).containsExactly(3);
        for (String table : List.of("agent_cart","agent_cart_line","intent","payment","agent_checkout_session")) {
            assertThat(db.queryForObject("SELECT count(*) FROM " + table,Integer.class)).isZero();
        }
    }

    @Test void repeatedCreateAndConflictingKey() throws Exception {
        String key = UUID.randomUUID().toString();
        var cart = call(send("/carts",key,TWO),201);
        mvc.perform(send("/carts",key,TWO)).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed","true"))
                .andExpect(jsonPath("$.id").value(cart.get("id").asText()));
        assertThat(call(send("/carts",key,BOTH),409).path("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(db.queryForObject("SELECT count(*) FROM agent_cart",Integer.class)).isOne();
    }

    @Test void expiryAppliesToAllOperationsAndLinesAreReclaimed() throws Exception {
        String path = "/carts/" + create().get("id").asText();
        db.update("UPDATE agent_cart SET expires_at=1");
        call(auth(get(path)),404);
        call(auth(put(path)).contentType("application/json").content(TWO),404);
        call(send(path+"/cancel",UUID.randomUUID().toString(),""),404);
        create();
        assertThat(db.queryForObject("SELECT count(*) FROM agent_cart_line",Integer.class)).isEqualTo(2);
    }

    @Test void invalidReplacementsPreserveExistingCart() throws Exception {
        var cart = create();
        String path = "/carts/" + cart.get("id").asText();
        for (String bad : List.of("{}", "{", "{\"line_items\":[null]}", TWO.replace(":2,",":1.5,"),
                TWO.replace(":2,",":0,"), TWO.replace(":2,",":2147483648,"))) {
            assertThat(call(auth(put(path)).contentType("application/json").content(bad),400)
                    .get("code").asText()).isEqualTo("INVALID_PARAMS");
        }
        var shortage = call(auth(put(path)).contentType("application/json").content("""
                {"line_items":[{"id":"501","quantity":3},{"id":"P-501","quantity":3}]}
                """),409);
        assertThat(shortage.get("code").asText()).isEqualTo("STOCK_NOT_ENOUGH");
        assertThat(shortage.get("param").asText()).isEqualTo("$.line_items[1].quantity");
        db.update("UPDATE product SET status='off_shelf' WHERE id=501");
        call(auth(put(path)).contentType("application/json").content(TWO),404);
        assertThat(call(auth(get(path)),200)).isEqualTo(cart);
        assertThat(call(auth(put(path)).contentType("application/json").content("{\"line_items\":[]}"),200)
                .at("/totals/1/amount").asInt()).isZero();
    }

    @Test void overflowRollsBackReplacedLines() throws Exception {
        var cart = create();
        String path = "/carts/" + cart.get("id").asText();
        db.update("UPDATE product SET price_cents=? WHERE id=501", Long.MAX_VALUE);
        call(auth(put(path)).contentType("application/json").content(BOTH),400);
        assertThat(call(auth(get(path)),200)).isEqualTo(cart);
    }
}
