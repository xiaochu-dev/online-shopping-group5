package com.group5.shop.agent.selection;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.support.ProductIdCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** 黄程宇 6-02。只存整车和加购时的报价，结算模块独立核对现价和库存。 */
@Service("agentCartService")
@Transactional
public class CartService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Buyer(String id, String name, String email, String phone) {}
    record Item(String id, String name, @JsonProperty("unit_amount") long price) {}
    record Amount(String type, long amount) {}
    record Line(String id, Item item, int quantity, List<Amount> totals) {}
    record Cart(String id, @JsonProperty("line_items") List<Line> lines, Buyer buyer,
                String currency, List<Amount> totals, @JsonProperty("continue_url") String url,
                @JsonProperty("expires_at") Instant expiresAt) {}
    private record Header(String id, Buyer buyer, long expiry) {}
    private final JdbcTemplate db;
    private final SelectionCatalog catalog;
    private final AgentPlatformProperties platform;

    public CartService(JdbcTemplate db, SelectionCatalog catalog, AgentPlatformProperties platform,
                       @Value("${agent.api-key:}") String key) {
        this.db = db;
        this.catalog = catalog;
        this.platform = platform;
        // 独立加载模块脚本，纯 Web 模式不需要 Agent 整车表。
        if (!key.isBlank()) {
            new ResourceDatabasePopulator(new ClassPathResource("schema/agent-selection.sql"))
                    .execute(Objects.requireNonNull(db.getDataSource()));
            List<String> cols = db.queryForList("SELECT name FROM pragma_table_info('agent_cart')", String.class);
            if (!cols.contains("buyer_phone")) {
                db.execute("ALTER TABLE agent_cart ADD COLUMN buyer_phone TEXT");
            }
        }
    }

    public Cart create(JsonNode request) {
        Buyer buyer = buyer(request.path("buyer"));
        List<Line> lines = quote(request.path("line_items"));
        Instant now = Instant.now();
        Header head = new Header("cart_" + UUID.randomUUID(), buyer, now.plus(1, ChronoUnit.DAYS).toEpochMilli());
        db.update("DELETE FROM agent_cart WHERE expires_at <= ?", now.toEpochMilli());
        db.update("INSERT INTO agent_cart(id,buyer_id,buyer_name,buyer_email,buyer_phone,expires_at) VALUES(?,?,?,?,?,?)",
                head.id(), buyer.id(), buyer.name(), buyer.email(), buyer.phone(), head.expiry());
        return save(head, lines);
    }

    @Transactional(readOnly = true)
    public Cart get(String id) {
        Header head = active(id);
        List<Line> lines = db.query("""
                SELECT product_id,name,unit_amount,quantity FROM agent_cart_line
                WHERE cart_id=? ORDER BY position
                """, (rs, i) -> line(new Item(rs.getString(1), rs.getString(2), rs.getLong(3)),
                rs.getInt(4)), id);
        return view(head, lines);
    }

    public Cart replace(String id, JsonNode request) {
        Header head = active(id);
        List<Line> lines = quote(request.path("line_items"));
        db.update("DELETE FROM agent_cart_line WHERE cart_id=?", id);
        return save(head, lines);
    }

    public Cart cancel(String id) {
        Cart result = get(id);
        db.update("DELETE FROM agent_cart WHERE id=?", id);
        return result;
    }

    private Header active(String id) {
        return db.query("""
                SELECT buyer_id,buyer_name,buyer_email,buyer_phone,expires_at FROM agent_cart
                WHERE id=? AND expires_at>?
                """, (rs, i) -> new Header(id,
                new Buyer(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                rs.getLong(5)), id, System.currentTimeMillis()).stream().findFirst()
                .orElseThrow(() -> new SelectionError(404, "CART_NOT_FOUND", "购物车不存在、已过期或已取消", "id"));
    }

    private Cart save(Header head, List<Line> lines) {
        int position = 0;
        for (Line line : lines) {
            db.update("""
                    INSERT INTO agent_cart_line(cart_id,position,product_id,name,unit_amount,quantity)
                    VALUES(?,?,?,?,?,?)
                    """, head.id(), position++, line.item().id(), line.item().name(),
                    line.item().price(), line.quantity());
        }
        return view(head, lines);
    }

    static Buyer buyer(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return new Buyer(null, null, null, null);
        if (!node.isObject()) throw SelectionError.invalid("$.buyer", "买家信息必须是对象");
        return new Buyer(field(node, "id"), field(node, "name"), field(node, "email"), field(node, "phone"));
    }

    private static String field(JsonNode node, String name) {
        var v = node.path(name);
        if (v.isNull() || v.isMissingNode()) return null;
        if (!v.isTextual() || v.textValue().length() > 255) {
            throw SelectionError.invalid("$.buyer." + name, "买家字段应为不超过 255 个字符的文本");
        }
        return v.textValue();
    }

    private List<Line> quote(JsonNode refs) {
        if (!refs.isArray()) throw SelectionError.invalid("$.line_items", "请提供商品数组");
        // 同一个 SKU 的不同写法先归一，合计数量再比较库存。
        Map<String,Integer> quantities = new LinkedHashMap<>();
        Map<String,String> paths = new HashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            String path = "$.line_items[" + i + "]";
            JsonNode ref = refs.get(i);
            String id = ref.path("id").textValue();
            if (id == null || id.isBlank()) throw SelectionError.invalid(path + ".id", "请提供商品编号");
            Long key = ProductIdCodec.parse(id);
            if (key == null) throw missing(path);
            id = ProductIdCodec.format(key);
            JsonNode qty = ref.path("quantity");
            if (!qty.isIntegralNumber() || !qty.canConvertToInt() || qty.intValue() <= 0) {
                throw SelectionError.invalid(path + ".quantity", "数量必须为正整数");
            }
            try {
                quantities.merge(id, qty.intValue(), Math::addExact);
            } catch (ArithmeticException ex) {
                throw SelectionError.invalid(path + ".quantity", "商品合计数量过大");
            }
            paths.put(id, path);
        }
        var goods = catalog.findByIds(quantities.keySet());
        List<Line> lines = new ArrayList<>();
        quantities.forEach((id, quantity) -> {
            var p = goods.get(id);
            String path = paths.get(id);
            if (p == null) throw missing(path);
            if (quantity > p.stock()) {
                throw new SelectionError(409, "STOCK_NOT_ENOUGH", "商品 " + id + " 库存不足", path + ".quantity");
            }
            lines.add(line(new Item(id, p.name(), p.price()), quantity));
        });
        return lines;
    }

    private static SelectionError missing(String path) {
        return new SelectionError(404, "PRODUCT_NOT_FOUND", "商品不存在或已下架", path + ".id");
    }

    private static Line line(Item item, int quantity) {
        long amount = Math.multiplyExact(item.price(), quantity);
        return new Line("li_" + item.id(), item, quantity, List.of(new Amount("subtotal", amount)));
    }

    private Cart view(Header head, List<Line> lines) {
        long sum = 0;
        for (Line line : lines) sum = Math.addExact(sum, line.totals().get(0).amount());
        return new Cart(head.id(), lines, head.buyer(), "CNY",
                List.of(new Amount("subtotal", sum), new Amount("total", sum)),
                platform.url("/"), Instant.ofEpochMilli(head.expiry()));
    }
}
