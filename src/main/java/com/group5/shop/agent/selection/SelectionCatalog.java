package com.group5.shop.agent.selection;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.port.ProductSnapshotPort;
import com.group5.shop.agent.checkout.support.ProductIdCodec;
import com.group5.shop.agent.gateway.AgentCatalog;
import com.group5.shop.agent.gateway.AgentFailure;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.product.domain.Category;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.service.CategoryQueryService;
import com.group5.shop.product.service.ProductDetailService;
import com.group5.shop.product.service.ProductQueryService;
import org.jsoup.Jsoup;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 黄程宇 6-01。每条可售记录就是一种规格，订购时始终传商品主键。 */
@Service
@Primary
public class SelectionCatalog implements ProductSnapshotPort, AgentCatalog {
    public record Goods(String id, String sku, String name, long price, int stock, String category,
                        String description, List<String> images, Map<String,String> attributes,
                        @JsonProperty("created_at") Instant createdAt,
                        @JsonProperty("updated_at") Instant updatedAt) {}
    public record Feed(int page, int size, int total, List<Goods> products) {}

    private final ProductQueryService query;
    private final ProductDetailService details;
    private final CategoryQueryService categories;
    private final AgentPlatformProperties platform;

    public SelectionCatalog(ProductQueryService query, ProductDetailService details,
                            CategoryQueryService categories, AgentPlatformProperties platform) {
        this.query = query;
        this.details = details;
        this.categories = categories;
        this.platform = platform;
    }

    @Transactional(readOnly = true)
    public Feed page(int page, int size) {
        if (page < 1) throw SelectionError.invalid("page", "页码从 1 开始");
        if (size < 1) throw SelectionError.invalid("size", "每页数量必须为正整数");
        size = Math.min(size, 100);
        // 与 Web 端完全相同的在售集合和排序，只组装本页的图文。
        var all = query.findOnSale();
        var rows = all.stream().skip((long) (page - 1) * size).limit(size).toList();
        return new Feed(page, size, all.size(), project(rows));
    }

    /** 批量只读端口。按首次请求顺序返回，缺失或不可售的 ID 不出现在结果中。 */
    @Transactional(readOnly = true)
    public Map<String, Goods> findByIds(Collection<String> ids) {
        Set<Long> requested = new LinkedHashSet<>();
        for (String id : ids) {
            Long key = ProductIdCodec.parse(id);
            if (key != null) requested.add(key);
        }
        if (requested.isEmpty()) return Map.of();
        Map<Long, Product> found = new HashMap<>();
        for (Product p : query.findOnSale()) {
            if (requested.contains(p.getId())) found.put(p.getId(), p);
        }
        var rows = requested.stream().map(found::get).filter(Objects::nonNull).toList();
        Map<String, Goods> result = new LinkedHashMap<>();
        for (Goods item : project(rows)) result.put(item.id(), item);
        return Collections.unmodifiableMap(result);
    }

    private List<Goods> project(List<Product> rows) {
        if (rows.isEmpty()) return List.of();
        var names = categories.listAll().stream().collect(Collectors.toMap(Category::getId, Category::getName));
        return rows.stream().map(p -> {
            String id = ProductIdCodec.format(p.getId());
            String text = description(p);
            Set<String> paths = new LinkedHashSet<>(details.imagesOf(p.getId()));
            if (paths.isEmpty()) paths.add(p.getImagePath());
            var images = paths.stream().filter(Objects::nonNull)
                    .filter(path -> path.matches("/?(uploads|images)/[\\w-]+\\.(?i:png|jpe?g)"))
                    .map(platform::url).toList();
            return new Goods(id, "SKU-" + id, p.getName(), p.getPriceCents(), p.getStock(),
                    names.getOrDefault(p.getCategoryId(), ""), text, images, attributes(text),
                    Instant.ofEpochMilli(p.getPublishedAt()), Instant.ofEpochMilli(p.getUpdatedAt()));
        }).toList();
    }

    // 只提取卖家明确写出的键值，不从标题猜规格，也不把多个选项合成一条商品。
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "(?:^|[\\s，,；;。])([\\p{IsHan}]{1,12})[：:]\\s*([^，,；;。\\n]{1,60})(?=[，,；;。\\n]|$)");

    static Map<String, String> attributes(String description) {
        var values = new LinkedHashMap<String,String>();
        var matcher = ATTRIBUTE.matcher(description);
        while (matcher.find()) {
            String value = matcher.group(2).strip();
            if (!value.isEmpty()) values.putIfAbsent(matcher.group(1), value);
        }
        return Collections.unmodifiableMap(values);
    }

    private static String description(Product p) {
        return Jsoup.parse(Objects.toString(p.getDescription(), "")).text();
    }

    private Optional<Product> lookup(Long id) {
        if (id == null) return Optional.empty();
        try {
            return Optional.of(details.get(id));
        } catch (BusinessException e) {
            if (e.getHttpStatus() == 404) return Optional.empty();
            throw e;
        }
    }

    /** 结算端必须能区分无此商品和有记录但已下架。 */
    @Override
    public Optional<ProductSnapshot> find(Long id) {
        return lookup(id).map(p -> new ProductSnapshot(id, p.getName(), p.getPriceCents(), p.getStock(),
                ProductStatus.ON_SALE.equals(p.getStatus())));
    }

    @Override
    public Item read(String externalId) {
        Product p = lookup(ProductIdCodec.parse(externalId))
                .filter(row -> ProductStatus.ON_SALE.equals(row.getStatus()) && row.getStock() > 0)
                .orElseThrow(() -> new AgentFailure(404, "PRODUCT_NOT_FOUND", "商品不存在或已下架",
                        "$.context.product_id"));
        String text = description(p);
        return new Item(externalId, p.getName(), text.substring(0, Math.min(text.length(), 4000)),
                p.getPriceCents(), p.getStock());
    }
}
