package com.group5.shop.agent.checkout.service;

import com.group5.shop.agent.checkout.port.ProductSnapshotPort;
import com.group5.shop.agent.checkout.port.ProductSnapshotPort.ProductSnapshot;
import com.group5.shop.agent.checkout.support.ProductIdCodec;
import com.group5.shop.agent.checkout.web.AgentApiException;
import com.group5.shop.agent.checkout.web.AgentErrorCode;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.LineItemRef;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 把协议里的 {@code line_items} 变成「能落库的明细行」。
 *
 * <h2>三件事</h2>
 * <ol>
 *   <li><b>合并同商品</b>：智能体可能把同一商品写两行，合并后数量相加，避免撞
 *       {@code (session_id, product_id)} 唯一索引；</li>
 *   <li><b>校验并取现价</b>：价格一律取商品表的当前值，不信任请求里可能夹带的金额；</li>
 *   <li><b>报错带路径</b>：协议要求错误对象有 {@code param}，这里精确到
 *       {@code $.line_items[i].quantity}，智能体可以据此改参数重试。</li>
 * </ol>
 *
 * <p><b>不在这一步判库存</b>：协议第 4.5 节明确「创建会话时不强制扣库存」，
 * 库存在 {@code complete} 时统一校验；这里判了反而会让「先建会话、等补货」的
 * 正常流程走不通。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Component
public class CheckoutLineResolver {

    private final ProductSnapshotPort productPort;

    public CheckoutLineResolver(ProductSnapshotPort productPort) {
        this.productPort = productPort;
    }

    /**
     * 解析明细。
     *
     * @param refs 协议里的 line_items（可能为 null）
     * @return 合并后的明细，订单与落库都基于它
     * @throws AgentApiException 商品不存在（404）、参数非法（400）、商品已下架（409）
     */
    public List<ResolvedLine> resolve(List<LineItemRef> refs) {
        if (refs == null || refs.isEmpty()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "line_items 不能为空，至少需要一件商品", "$.line_items");
        }

        // 第一遍：参数校验 + 同商品合并，先不查库，报错顺序与请求顺序一致
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (int i = 0; i < refs.size(); i++) {
            LineItemRef ref = refs.get(i);
            if (ref == null || ref.id() == null || ref.id().isBlank()) {
                throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                        "第 " + (i + 1) + " 行缺少商品 id", "$.line_items[" + i + "].id");
            }
            Integer quantity = ref.quantity();
            if (quantity == null || quantity <= 0) {
                throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                        "第 " + (i + 1) + " 行的数量必须是正整数", "$.line_items[" + i + "].quantity");
            }
            merged.merge(ref.id().trim(), quantity, Integer::sum);
        }

        // 第二遍：商品是否存在、是否在售
        List<ResolvedLine> lines = new ArrayList<>(merged.size());
        for (Map.Entry<String, Integer> entry : merged.entrySet()) {
            String agentId = entry.getKey();
            int quantity = entry.getValue();
            Long productId = ProductIdCodec.parse(agentId);
            Optional<ProductSnapshot> found = productId == null
                    ? Optional.empty() : productPort.find(productId);
            if (found.isEmpty()) {
                throw new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                        "商品 " + agentId + " 不存在", "$.line_items[*].id");
            }
            ProductSnapshot product = found.get();
            if (!product.onSale()) {
                throw new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH,
                        "商品 " + agentId + " 当前不在售，无法结算", "$.line_items[*].id");
            }
            lines.add(new ResolvedLine(product.id(), product.name(), quantity,
                    product.priceCents(), product.stock()));
        }
        return lines;
    }

    /**
     * 解析后的一行（尚未落库）。
     *
     * @param productId    本地商品 id
     * @param name         商品名（当前值）
     * @param quantity     数量
     * @param unitPriceCents 当前单价（分）
     * @param stock        当前库存，complete 时用它先给一次快速判断
     */
    public record ResolvedLine(Long productId, String name, int quantity,
                               long unitPriceCents, int stock) {

        public long lineTotal() {
            return unitPriceCents * quantity;
        }
    }
}
