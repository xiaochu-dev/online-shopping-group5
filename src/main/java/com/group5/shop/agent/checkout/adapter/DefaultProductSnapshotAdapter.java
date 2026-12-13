package com.group5.shop.agent.checkout.adapter;

import com.group5.shop.agent.checkout.port.ProductSnapshotPort;
import com.group5.shop.common.constant.ProductStatus;
import com.group5.shop.product.domain.Product;
import com.group5.shop.product.domain.ProductMapper;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 商品只读端口的临时实现：直接读 {@code product} 表（第 6 次迭代）。
 *
 * <p><b>这是过渡实现</b>。按组内边界，商品表归黄程宇，结算模块不该直接查它；
 * 但他的 feed/只读接口（6-01）还没合并，先在这里顶上，保证结算能独立开发和自测。
 * 他那边就绪后，把本类改成调用他的只读服务即可，结算服务无需改动。</p>
 *
 * <p>口径说明：只有 {@code on_sale} 算「能卖」；{@code frozen}（交易中）、
 * {@code off_shelf}（自动下架）、{@code delisted} 都不进结算。
 * 与 {@code ProductQueryService.findOnSale()} 的在售判断保持一致。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Component
public class DefaultProductSnapshotAdapter implements ProductSnapshotPort {

    private final ProductMapper productMapper;

    public DefaultProductSnapshotAdapter(ProductMapper productMapper) {
        this.productMapper = productMapper;
    }

    @Override
    public Optional<ProductSnapshot> find(Long productId) {
        if (productId == null) {
            return Optional.empty();
        }
        Product product = productMapper.selectById(productId);
        if (product == null) {
            return Optional.empty();
        }
        return Optional.of(new ProductSnapshot(
                product.getId(),
                product.getName() == null ? "" : product.getName(),
                product.getPriceCents() == null ? 0L : product.getPriceCents(),
                product.getStock() == null ? 0 : product.getStock(),
                ProductStatus.ON_SALE.equals(product.getStatus())));
    }
}
