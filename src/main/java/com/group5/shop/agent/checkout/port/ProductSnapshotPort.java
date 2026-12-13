package com.group5.shop.agent.checkout.port;

import java.util.Optional;

/**
 * 商品只读端口（消费方：结算模块，提供方：商品中心 / 黄程宇 6-01）。
 *
 * <p>结算只关心五件事：能不能卖、多少钱、叫什么、还有几件、是不是这个 id。
 * 所以这里刻意只暴露这五项，不把 {@code Product} 实体传过来——商品表结构
 * （规格、图片、分类）还会变，结算不该跟着变。</p>
 *
 * <p><b>当前状态</b>：商品中心的分页 feed 还没合并进来，先用
 * {@link com.group5.shop.agent.checkout.adapter.DefaultProductSnapshotAdapter}
 * 直接读 {@code product} 表顶上；黄程宇的只读接口就绪后，换掉那一个类即可，
 * 结算服务一行都不用改。</p>
 *
 * @author 周到（第 6 次迭代）
 */
public interface ProductSnapshotPort {

    /**
     * 按商城商品 id 取快照。
     *
     * @param productId 本地商品主键
     * @return 商品存在时返回快照；不存在时 {@link Optional#empty()}
     */
    Optional<ProductSnapshot> find(Long productId);

    /**
     * 商品快照（跨模块传输对象）。
     *
     * @param id         本地商品 id
     * @param name       商品名
     * @param priceCents 当前售价（分）
     * @param stock      当前库存
     * @param onSale     是否在售（下架/冻结都算不能卖）
     */
    record ProductSnapshot(Long id, String name, long priceCents, int stock, boolean onSale) {
    }
}
