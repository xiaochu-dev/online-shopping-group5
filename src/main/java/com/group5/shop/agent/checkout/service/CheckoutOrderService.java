package com.group5.shop.agent.checkout.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.group5.shop.agent.checkout.domain.CheckoutLine;
import com.group5.shop.agent.checkout.domain.CheckoutLineMapper;
import com.group5.shop.agent.checkout.domain.CheckoutSession;
import com.group5.shop.agent.checkout.domain.CheckoutSessionMapper;
import com.group5.shop.agent.checkout.port.ProductSnapshotPort;
import com.group5.shop.agent.checkout.port.ProductSnapshotPort.ProductSnapshot;
import com.group5.shop.agent.checkout.service.CheckoutSessionService.Outcome;
import com.group5.shop.agent.checkout.web.AgentApiException;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.CompleteRequest;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.OrderView;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.SessionResponse;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.ShippingAddress;
import com.group5.shop.agent.checkout.web.AgentErrorCode;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.cart.port.CartCheckoutLine;
import com.group5.shop.cart.port.OrderCreatePort;
import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.common.util.TimeUtils;
import com.group5.shop.portal.service.OrderCreateProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 完成结算：把会话变成一张真实的待支付订单（第 6 次迭代 6-04）。
 *
 * <h2>为什么不重写下单逻辑</h2>
 * <p>下单这件事迭代 4 已经收在 {@link OrderCreateProvider} 一处了：扣库存带库存条件、
 * 订单头与明细快照、首件商品兼容列、地址兜底，全在里面。这里只做「结算会话 → 下单入参」
 * 的翻译，然后调它。复制一份写在这里，等于把「下单即扣库存」这条规则写成两份，
 * 迟早一份改了一份没改。</p>
 *
 * <h2>智能体为什么要整单回滚</h2>
 * <p>Web 购物车允许部分成功（缺货件跳过、其余照常下单），因为顾客能看见提示、能接受。
 * 智能体不行：它一次只为「这张会话」负责，少发一件就变成「顾客不知道的订单」。
 * 所以这里一旦发现任一件下不了，就抛 {@code STOCK_NOT_ENOUGH}，同一事务整体回滚——
 * 已经扣掉的库存、已经插入的订单一起撤销。</p>
 *
 * <h2>怎么保证不多下单</h2>
 * <p>三道闸：</p>
 * <ol>
 *   <li><b>状态条件更新</b>：{@code UPDATE ... WHERE id=? AND status='in_progress'}，
 *       影响 0 行说明别人已经先完成了，按最新状态回 200 重放或 409；</li>
 *   <li><b>唯一索引</b> {@code uk_agent_checkout_order}：一个会话最多一张订单，换幂等键也绕不过；</li>
 *   <li><b>幂等键比对</b>：同键重放返回 200 + {@code Idempotent-Replayed: true}；换键再提交
 *       返回 409 {@code ORDER_ALREADY_EXISTS}，并把原订单带回。</li>
 * </ol>
 *
 * @author 周到（第 6 次迭代）
 */
@Service
public class CheckoutOrderService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutOrderService.class);

    private final CheckoutSessionMapper sessionMapper;
    private final CheckoutLineMapper lineMapper;
    private final CheckoutSessionService sessionService;
    private final CheckoutViewAssembler assembler;
    private final BuyerIdentityService identityService;
    private final ProductSnapshotPort productPort;
    private final OrderCreateProvider orderCreateProvider;

    public CheckoutOrderService(CheckoutSessionMapper sessionMapper,
                                CheckoutLineMapper lineMapper,
                                CheckoutSessionService sessionService,
                                CheckoutViewAssembler assembler,
                                BuyerIdentityService identityService,
                                ProductSnapshotPort productPort,
                                OrderCreateProvider orderCreateProvider) {
        this.sessionMapper = sessionMapper;
        this.lineMapper = lineMapper;
        this.sessionService = sessionService;
        this.assembler = assembler;
        this.identityService = identityService;
        this.productPort = productPort;
        this.orderCreateProvider = orderCreateProvider;
    }

    // ==================================================================
    // 4.4 完成下单
    // ==================================================================

    /**
     * 完成结算，生成待支付订单。
     *
     * <p>12-15 补充澄清后的买家口径：按 {@code buyer.phone} 找商城账号，未注册就自动建号
     * （{@link BuyerIdentityService}）；订单必须归属注册账号。{@code shipping_address} 可选：
     * 传了就把收货人/电话/地址写进订单快照，没传也照常生成待支付单（发货前再校验地址）。</p>
     *
     * @param sessionId      会话 id
     * @param idempotencyKey 请求头 {@code Idempotency-Key}
     * @param request        协议 4.4 的请求体（buyer.phone、可选 shipping_address）
     * @return 会话响应（status=completed，带 order），以及是否为重放
     */
    @Transactional
    public Outcome<SessionResponse> complete(String sessionId, String idempotencyKey, CompleteRequest request) {
        String key = requireKey(idempotencyKey);
        CheckoutSession session = sessionService.requireSession(sessionId);

        // 已经完成过：同键=重放，换键=冲突但把原订单带回去
        if (session.completed()) {
            return replayOrConflict(session, key);
        }
        if (session.canceled()) {
            throw new AgentApiException(AgentErrorCode.SESSION_CANCELED,
                    "会话已取消，无法完成下单；如需继续购买请重新创建结算会话", null);
        }

        // 买家：手机号是身份锚；未注册则在本事务里自动建号（后续失败会一起回滚）
        String phone = request == null || request.buyer() == null ? null : request.buyer().phone();
        Buyer buyer = identityService.resolveOrRegister(phone);

        // 收货地址：可选，未传时订单仍可生成
        ShippingAddress shipping = request == null ? null : request.shippingAddress();
        String recipient = shipping == null ? null : shipping.recipient();
        String shipPhone = shipping == null ? null : shipping.phone();
        String shipAddress = shipping == null ? null : shipping.address();

        // 明细按「会话行 + 商品现价」重建，顺便做一次快速库存判断
        List<CheckoutLine> lines = lineMapper.selectBySession(session.getId());
        if (lines.isEmpty()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "会话里没有商品，无法下单", "$.line_items");
        }
        List<CheckoutLine> refreshed = new ArrayList<>(lines.size());
        long total = 0;
        for (int i = 0; i < lines.size(); i++) {
            final int index = i;
            CheckoutLine line = lines.get(i);
            ProductSnapshot product = productPort.find(line.getProductId())
                    .orElseThrow(() -> new AgentApiException(AgentErrorCode.PRODUCT_NOT_FOUND,
                            "商品 " + line.getProductId() + " 已不存在，请重新创建结算会话",
                            "$.line_items[" + index + "].id"));
            if (!product.onSale()) {
                throw new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH,
                        "商品 " + product.name() + " 当前不在售", "$.line_items[" + index + "].id");
            }
            if (product.stock() < line.getQuantity()) {
                throw new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH,
                        "商品 " + product.name() + " 库存不足（仅剩 " + product.stock()
                                + " 件，需 " + line.getQuantity() + " 件）",
                        "$.line_items[" + index + "].quantity");
            }
            line.setUnitPriceCents(product.priceCents());
            line.setProductName(product.name());
            refreshed.add(line);
            total += line.lineTotal();
        }

        long now = TimeUtils.nowMillis();

        // 抢占「完成资格」：只有仍处于 in_progress 的会话才写得进去
        int claimed = sessionMapper.update(null, Wrappers.<CheckoutSession>lambdaUpdate()
                .eq(CheckoutSession::getId, session.getId())
                .eq(CheckoutSession::getStatus, CheckoutSession.IN_PROGRESS)
                .set(CheckoutSession::getStatus, CheckoutSession.COMPLETED)
                .set(CheckoutSession::getCompleteKey, key)
                .set(CheckoutSession::getCompletedAt, now)
                .set(CheckoutSession::getUpdatedAt, now)
                .set(CheckoutSession::getTotalCents, total));
        if (claimed != 1) {
            CheckoutSession latest = sessionMapper.selectById(session.getId());
            if (latest != null && latest.completed()) {
                return replayOrConflict(latest, key);
            }
            throw new AgentApiException(AgentErrorCode.SESSION_CANCELED,
                    "会话状态已变化（可能已取消），请重新查询", null);
        }

        // 金额与单价按现价落库，之后订单与响应都以它为准
        for (CheckoutLine line : refreshed) {
            lineMapper.update(null, Wrappers.<CheckoutLine>lambdaUpdate()
                    .eq(CheckoutLine::getId, line.getId())
                    .set(CheckoutLine::getUnitPriceCents, line.getUnitPriceCents())
                    .set(CheckoutLine::getProductName, line.getProductName()));
        }

        // 调下单服务：同一事务，扣库存 + 建订单 + 明细快照；地址可空（智能体单允许后补）
        OrderCreatePort.Result result = createOrder(buyer, refreshed, recipient, shipPhone, shipAddress);

        // 关联订单：唯一索引兜底，一个会话只能有一张单；同时回写解析出的买家账号
        sessionMapper.update(null, Wrappers.<CheckoutSession>lambdaUpdate()
                .eq(CheckoutSession::getId, session.getId())
                .set(CheckoutSession::getBuyerId, buyer.getId())
                .set(CheckoutSession::getOrderId, result.orderId())
                .set(CheckoutSession::getOrderNo, result.orderNo())
                .set(CheckoutSession::getUpdatedAt, TimeUtils.nowMillis()));

        session.setBuyerId(buyer.getId());
        session.setStatus(CheckoutSession.COMPLETED);
        session.setCompleteKey(key);
        session.setCompletedAt(now);
        session.setOrderId(result.orderId());
        session.setOrderNo(result.orderNo());
        session.setTotalCents(total);

        log.info("智能体下单成功：session={} order={} buyer={} total={}",
                session.getId(), result.orderNo(), buyer.getId(), total);
        return new Outcome<>(assembler.assemble(session, refreshed), false);
    }

    // ==================================================================
    // 内部
    // ==================================================================

    /**
     * 调下单服务，并把它的「部分成功」翻译成整单失败。
     *
     * <p>{@link OrderCreateProvider} 的 Web 语义是逐件拦截、其余照常下单，所以缺货时它
     * 仍会返回一张「少了那件」的订单。智能体这里不能接受这种结果：抛异常把事务整体回滚，
     * 那部分已经扣掉的库存和已建的订单会一起撤销。</p>
     */
    private OrderCreatePort.Result createOrder(Buyer buyer, List<CheckoutLine> lines,
                                               String recipientName, String contactPhone, String address) {
        List<CartCheckoutLine> request = lines.stream()
                .map(line -> new CartCheckoutLine(line.getProductId(), line.getQuantity(),
                        line.getUnitPriceCents() == null ? 0L : line.getUnitPriceCents()))
                .toList();
        OrderCreatePort.Result result;
        try {
            result = orderCreateProvider.createOrderForAgent(
                    buyer.getId(), request, recipientName, contactPhone, address);
        } catch (BusinessException ex) {
            throw translate(ex);
        }
        if (result.partial()) {
            throw new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH,
                    "下单失败，整单未提交：" + result.shortageText(), "$.line_items");
        }
        return result;
    }

    /** 把下单服务的业务异常翻成协议错误：智能体只认 type/code/param */
    private AgentApiException translate(BusinessException ex) {
        String message = ex.getMessage() == null ? "" : ex.getMessage();
        if (message.contains("交易地点") || message.contains("默认交易地点")) {
            return new AgentApiException(AgentErrorCode.INVALID_PARAMS, message, "$.buyer.id");
        }
        if (message.contains("登录") || message.contains("买家不存在")) {
            return new AgentApiException(AgentErrorCode.BUYER_NOT_BOUND, message, "$.buyer.id");
        }
        return new AgentApiException(AgentErrorCode.STOCK_NOT_ENOUGH, message, "$.line_items");
    }

    /** 已完成会话的再次提交：同键重放原响应，换键按协议返回 409 + 原订单 */
    private Outcome<SessionResponse> replayOrConflict(CheckoutSession session, String key) {
        List<CheckoutLine> lines = lineMapper.selectBySession(session.getId());
        if (key.equals(session.getCompleteKey())) {
            return new Outcome<>(assembler.assemble(session, lines), true);
        }
        Optional<OrderView> order = Optional.ofNullable(assembler.orderOf(session));
        throw new AgentApiException(AgentErrorCode.ORDER_ALREADY_EXISTS,
                "该结算会话已生成订单 " + session.getOrderNo() + "，未重复下单",
                null, order.map(view -> Map.<String, Object>of("order", view)).orElse(null));
    }

    private String requireKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "缺少请求头 Idempotency-Key（UUID v4，创建会话与完成下单必带）",
                    "$header.Idempotency-Key");
        }
        if (idempotencyKey.length() > 255) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "Idempotency-Key 长度不能超过 255 字符", "$header.Idempotency-Key");
        }
        return idempotencyKey.trim();
    }
}
