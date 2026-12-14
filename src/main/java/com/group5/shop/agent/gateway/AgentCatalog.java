package com.group5.shop.agent.gateway;

import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.product.service.ProductDetailService;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;

/** 只读投影。选购模块若改用其他 SKU 规则，可提供 @Primary 的同接口实现。 */
public interface AgentCatalog {
    record Item(String id, String name, String description, long priceCents, int stock) {}
    Item read(String externalId);
}

@Component
final class ShopCatalog implements AgentCatalog {
    private final ProductDetailService products;

    ShopCatalog(ProductDetailService products) {
        this.products = products;
    }

    @Override public Item read(String externalId) {
        try {
            String value = externalId.replaceFirst("^P-", "");
            if (!value.matches("[1-9][0-9]{0,18}")) throw missing();
            var product = products.get(Long.valueOf(value));
            if (!ProductStatus.ON_SALE.equals(product.getStatus()) || product.getStock() <= 0) throw missing();
            String description = Jsoup.parse(product.getDescription() == null ? "" : product.getDescription()).text();
            return new Item(externalId, product.getName(),
                    description.substring(0, Math.min(description.length(), 4000)),
                    product.getPriceCents(), product.getStock());
        } catch (NumberFormatException ex) {
            throw missing();
        } catch (BusinessException ex) {
            if (ex.getHttpStatus() == 404) throw missing();
            throw ex;
        }
    }

    private AgentFailure missing() {
        return new AgentFailure(404, "PRODUCT_NOT_FOUND", "商品不存在或已下架", "$.context.product_id");
    }
}
