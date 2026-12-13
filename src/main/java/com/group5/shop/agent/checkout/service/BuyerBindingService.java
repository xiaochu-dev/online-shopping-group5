package com.group5.shop.agent.checkout.service;

import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.domain.BuyerBinding;
import com.group5.shop.agent.checkout.domain.BuyerBindingMapper;
import com.group5.shop.agent.checkout.web.AgentApiException;
import com.group5.shop.agent.checkout.web.AgentErrorCode;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.common.util.TimeUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 平台买家 → 本地账号的绑定（第 6 次迭代 6-03）。
 *
 * <h2>为什么必须有这一步</h2>
 * <p>协议里 {@code complete} 只带 {@code buyer:{id,name}}，没有商城的登录态。
 * 如果按 id 猜、或默认挂给某位真实用户，就会出现「别人替你下单」；
 * 如果按邮箱匹配，{@code buyer} 表里根本没有邮箱列。所以采用显式绑定：
 * 顾客登录商城后把平台 buyer.id 认领到自己账号下，绑定关系落
 * {@code agent_buyer_binding}，之后智能体拿这个 id 下单才被接受。</p>
 *
 * <h2>未绑定时怎么引导</h2>
 * <p>错误对象里的 {@code message} 直接带绑定页地址（{@code /agent/bind?platform_buyer_id=...}），
 * 智能体把这句话转给顾客即可。这比返回一个「请先注册」的空话有用——顾客点开就能认领。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Service
public class BuyerBindingService {

    private final BuyerBindingMapper bindingMapper;
    private final BuyerMapper buyerMapper;
    private final AgentPlatformProperties properties;

    public BuyerBindingService(BuyerBindingMapper bindingMapper,
                               BuyerMapper buyerMapper,
                               AgentPlatformProperties properties) {
        this.bindingMapper = bindingMapper;
        this.buyerMapper = buyerMapper;
        this.properties = properties;
    }

    /**
     * 取「可以下单的」绑定买家：必须已绑定，且填了默认交易地点。
     *
     * <p>地址在这里就拦住，而不是等到 {@code complete}：结算会话建出来就是要下单的，
     * 没有交付地点的会话只会在最后一步失败，顾客白点一遍。</p>
     *
     * @param platformBuyerId 平台侧 buyer.id
     * @return 本地买家
     */
    public Buyer requireCheckoutBuyer(String platformBuyerId) {
        Buyer buyer = requireBoundBuyer(platformBuyerId);
        String place = buyer.getDefaultPlace() == null ? "" : buyer.getDefaultPlace().trim();
        if (place.isEmpty()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "商城账号「" + buyer.getUsername() + "」还没有默认交易地点，请登录商城在「个人资料」里补填后再结算",
                    "$.buyer.id");
        }
        return buyer;
    }

    /**
     * 取绑定买家（不校验地址）。
     *
     * @param platformBuyerId 平台侧 buyer.id
     * @return 本地买家
     */
    public Buyer requireBoundBuyer(String platformBuyerId) {
        if (platformBuyerId == null || platformBuyerId.isBlank()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "缺少平台买家 id（buyer.id）", "$.buyer.id");
        }
        BuyerBinding binding = bindingMapper.selectById(platformBuyerId.trim());
        Buyer buyer = binding == null ? null : buyerMapper.selectById(binding.getBuyerId());
        if (buyer == null) {
            throw new AgentApiException(AgentErrorCode.BUYER_NOT_BOUND,
                    "平台买家 " + platformBuyerId.trim() + " 尚未绑定商城账号。"
                            + "请先在商城登录，打开 " + bindUrl(platformBuyerId.trim()) + " 完成绑定后再下单",
                    "$.buyer.id");
        }
        return buyer;
    }

    /** 绑定页地址（给顾客点、给智能体转述） */
    public String bindUrl(String platformBuyerId) {
        return properties.url("/agent/bind?platform_buyer_id="
                + URLEncoder.encode(platformBuyerId == null ? "" : platformBuyerId, StandardCharsets.UTF_8));
    }

    /** 查绑定关系，供绑定页展示「当前绑到谁」 */
    public BuyerBinding findByPlatformId(String platformBuyerId) {
        return platformBuyerId == null || platformBuyerId.isBlank()
                ? null : bindingMapper.selectById(platformBuyerId.trim());
    }

    /**
     * 把平台买家绑定到当前登录的商城账号。
     *
     * <p>已绑到<b>同一账号</b>时是幂等的（重复点确认不报错）；
     * 已绑到<b>别的账号</b>时拒绝——否则任何人都能把别人的平台身份抢过来。
     *
     * @param platformBuyerId 平台侧 buyer.id
     * @param buyerId         当前登录的买家
     * @param note            备注（留痕，如「网页自助绑定」）
     */
    @Transactional
    public void bind(String platformBuyerId, Long buyerId, String note) {
        if (platformBuyerId == null || platformBuyerId.isBlank()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS, "缺少平台买家 id", "$.buyer.id");
        }
        if (buyerId == null) {
            throw new AgentApiException(AgentErrorCode.UNAUTHORIZED, "请先登录商城账号", null);
        }
        String platformId = platformBuyerId.trim();
        BuyerBinding existing = bindingMapper.selectById(platformId);
        long now = TimeUtils.nowMillis();
        if (existing == null) {
            BuyerBinding binding = new BuyerBinding();
            binding.setPlatformBuyerId(platformId);
            binding.setBuyerId(buyerId);
            binding.setNote(note == null ? "" : note);
            binding.setCreatedAt(now);
            binding.setUpdatedAt(now);
            bindingMapper.insert(binding);
            return;
        }
        if (!buyerId.equals(existing.getBuyerId())) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "该平台账号已绑定到另一个商城账号，如需更换请先在原账号解绑", "$.buyer.id");
        }
        existing.setUpdatedAt(now);
        bindingMapper.updateById(existing);
    }
}
