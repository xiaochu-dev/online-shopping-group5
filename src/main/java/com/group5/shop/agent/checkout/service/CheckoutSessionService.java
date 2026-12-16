package com.group5.shop.agent.checkout.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import com.group5.shop.agent.checkout.domain.CheckoutLine;
import com.group5.shop.agent.checkout.domain.CheckoutLineMapper;
import com.group5.shop.agent.checkout.domain.CheckoutSession;
import com.group5.shop.agent.checkout.domain.CheckoutSessionMapper;
import com.group5.shop.agent.checkout.service.CheckoutLineResolver.ResolvedLine;
import com.group5.shop.agent.checkout.web.AgentApiException;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.CreateSessionRequest;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.SessionResponse;
import com.group5.shop.agent.checkout.web.AgentCheckoutDtos.UpdateSessionRequest;
import com.group5.shop.agent.checkout.web.AgentErrorCode;
import com.group5.shop.common.util.TimeUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 结算会话的创建、查询、修改、取消（第 6 次迭代 6-03）。
 *
 * <h2>谁在什么时候决定金额</h2>
 * <p>创建和修改时按<b>商品现价</b>重算（协议把会话金额定为权威，不能拿智能体传来的
 * 价格），单价作为快照写进明细；完成下单时会再刷新一次现价，把两次之间的改价反映到
 * 最终订单与总额里。</p>
 *
 * <h2>幂等</h2>
 * <p>创建用 {@code Idempotency-Key} + 唯一索引 {@code uk_agent_checkout_create_key}：
 * 同一个键重放返回原会话（响应头 {@code Idempotent-Replayed: true}），换请求体复用同一个键
 * 则报 {@code IDEMPOTENCY_KEY_REUSED}——否则智能体重试时改了数量，却拿到旧会话，
 * 顾客会以为改动生效了。</p>
 *
 * <h2>为什么状态判断都带条件</h2>
 * <p>「先读状态、再写」在两条路同时到达时会互相覆盖（完成与取消可以同时打到一个会话上）。
 * 所以状态变更一律写成 {@code UPDATE ... WHERE id = ? AND status = 'in_progress'}：
 * 影响 0 行就说明状态已经变了，按最新状态回错误或重放，不靠内存里的旧值猜。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Service
public class CheckoutSessionService {

    /** 会话 id 前缀，便于日志里一眼认出 */
    private static final String ID_PREFIX = "cs_";

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final CheckoutSessionMapper sessionMapper;
    private final CheckoutLineMapper lineMapper;
    private final CheckoutLineResolver lineResolver;
    private final CheckoutViewAssembler assembler;
    private final AgentPlatformProperties properties;

    private final SecureRandom random = new SecureRandom();

    public CheckoutSessionService(CheckoutSessionMapper sessionMapper,
                                  CheckoutLineMapper lineMapper,
                                  CheckoutLineResolver lineResolver,
                                  CheckoutViewAssembler assembler,
                                  AgentPlatformProperties properties) {
        this.sessionMapper = sessionMapper;
        this.lineMapper = lineMapper;
        this.lineResolver = lineResolver;
        this.assembler = assembler;
        this.properties = properties;
    }

    // ==================================================================
    // 4.1 创建
    // ==================================================================

    /**
     * 创建结算会话。
     *
     * <p>12-15 补充澄清后的口径：{@code buyer} 四字段均可选，创建阶段不要求已绑定商城账号、
     * 也不要求先填地址——买家的商城账号在 {@code complete} 时按 {@code buyer.phone} 解析/自动建号
     * （见 {@link BuyerIdentityService}），{@code shipping_address} 也是 {@code complete} 才传。</p>
     *
     * @param request        协议 4.1 的请求体
     * @param idempotencyKey 请求头 {@code Idempotency-Key}
     * @return 会话响应，以及「是否为重放」
     */
    @Transactional
    public Outcome<SessionResponse> create(CreateSessionRequest request, String idempotencyKey) {
        String key = requireKey(idempotencyKey);
        CreateSessionRequest body = request == null
                ? new CreateSessionRequest(null, null, null) : request;
        String platformBuyerId = text(body.buyer() == null ? null : body.buyer().id());
        String platformBuyerName = text(body.buyer() == null ? null : body.buyer().name());
        String platformBuyerPhone = text(body.buyer() == null ? null : body.buyer().phone());

        // 1) 明细：合并、校验、取现价（创建阶段不扣库存、不碰买家账号）
        String currency = normalizeCurrency(body.currency());
        List<ResolvedLine> lines = lineResolver.resolve(body.lineItems());
        String fingerprint = fingerprint(platformBuyerId, platformBuyerPhone, currency, lines);

        // 2) 同一个键先查一遍（正常重试走这里，命中唯一索引是并发兜底）
        CheckoutSession existing = findByCreateKey(key);
        if (existing != null) {
            return replay(existing, fingerprint);
        }

        long now = TimeUtils.nowMillis();
        CheckoutSession session = new CheckoutSession();
        session.setId(newSessionId(now));
        session.setPlatformBuyerId(platformBuyerId);
        session.setPlatformBuyerName(platformBuyerName);
        // 买家账号要到 complete 才能确定：这里先占 0，完成时回写真实 buyer_id
        session.setBuyerId(0L);
        session.setCurrency(currency);
        session.setStatus(CheckoutSession.IN_PROGRESS);
        session.setTotalCents(totalOf(lines));
        session.setCreateKey(key);
        session.setCreateHash(fingerprint);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        session.setExpiresAt(now + properties.checkoutExpireMillis());

        try {
            sessionMapper.insert(session);
        } catch (DataAccessException ex) {
            // 并发下同一键可能已经被另一个请求插进去：回读一次，按重放处理
            CheckoutSession winner = findByCreateKey(key);
            if (winner != null) {
                return replay(winner, fingerprint);
            }
            throw ex;
        }

        insertLines(session.getId(), lines, now);
        return new Outcome<>(assembler.assemble(session, toEntities(session.getId(), lines, now)), false);
    }

    // ==================================================================
    // 4.3 查询
    // ==================================================================

    /** 查询会话的权威状态；不存在或已过期按 404 处理（协议 4.3） */
    @Transactional(readOnly = true)
    public SessionResponse get(String sessionId) {
        CheckoutSession session = requireSession(sessionId);
        return assembler.assemble(session, lineMapper.selectBySession(session.getId()));
    }

    // ==================================================================
    // 4.2 修改
    // ==================================================================

    /**
     * 全量替换明细。
     *
     * <p>只有 {@code in_progress} 能改；已完成/已取消一律 409，避免「订单已生成还改金额」。
     * 改数量<b>不动库存</b>：库存在 complete 时统一校验扣减（协议 4.5）。</p>
     */
    @Transactional
    public SessionResponse update(String sessionId, UpdateSessionRequest request) {
        CheckoutSession session = requireSession(sessionId);
        if (!session.inProgress()) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_EDITABLE,
                    "会话当前状态为 " + session.getStatus() + "，不能修改明细", null);
        }

        List<ResolvedLine> lines = lineResolver.resolve(request == null ? null : request.lineItems());
        long now = TimeUtils.nowMillis();
        long total = totalOf(lines);

        // 状态条件更新放在最前：万一另一个请求刚好完成/取消了会话，这里 0 行就该停手
        int updated = sessionMapper.update(null, Wrappers.<CheckoutSession>lambdaUpdate()
                .eq(CheckoutSession::getId, sessionId)
                .eq(CheckoutSession::getStatus, CheckoutSession.IN_PROGRESS)
                .set(CheckoutSession::getTotalCents, total)
                .set(CheckoutSession::getUpdatedAt, now));
        if (updated != 1) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_EDITABLE,
                    "会话状态已变化，请重新查询后再修改", null);
        }

        lineMapper.deleteBySession(sessionId);
        insertLines(sessionId, lines, now);

        session.setTotalCents(total);
        session.setUpdatedAt(now);
        return assembler.assemble(session, toEntities(sessionId, lines, now));
    }

    // ==================================================================
    // 4.5 取消
    // ==================================================================

    /**
     * 取消会话。
     *
     * <p>已完成的会话返回 405（协议 4.5）；已取消的会话再取消，同一个键算重放（200），
     * 换了键返回 405——不重放也不重复做任何事。</p>
     */
    @Transactional
    public Outcome<SessionResponse> cancel(String sessionId, String idempotencyKey) {
        CheckoutSession session = requireSession(sessionId);
        if (session.completed()) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_CANCELABLE,
                    "会话已生成订单，不能取消；如不需要这笔订单，请到商城「我的订单」里取消订单", null);
        }
        if (session.canceled()) {
            if (idempotencyKey != null && idempotencyKey.equals(session.getCancelKey())) {
                return new Outcome<>(assembler.assemble(session,
                        lineMapper.selectBySession(session.getId())), true);
            }
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_CANCELABLE,
                    "会话已取消", null);
        }

        long now = TimeUtils.nowMillis();
        int updated = sessionMapper.update(null, Wrappers.<CheckoutSession>lambdaUpdate()
                .eq(CheckoutSession::getId, sessionId)
                .eq(CheckoutSession::getStatus, CheckoutSession.IN_PROGRESS)
                .set(CheckoutSession::getStatus, CheckoutSession.CANCELED)
                .set(CheckoutSession::getCancelKey, idempotencyKey)
                .set(CheckoutSession::getCanceledAt, now)
                .set(CheckoutSession::getUpdatedAt, now));
        if (updated != 1) {
            CheckoutSession latest = sessionMapper.selectById(sessionId);
            if (latest != null && latest.canceled() && idempotencyKey != null
                    && idempotencyKey.equals(latest.getCancelKey())) {
                return new Outcome<>(assembler.assemble(latest,
                        lineMapper.selectBySession(latest.getId())), true);
            }
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_CANCELABLE,
                    "会话状态已变化，无法取消", null);
        }

        session.setStatus(CheckoutSession.CANCELED);
        session.setCancelKey(idempotencyKey);
        session.setCanceledAt(now);
        session.setUpdatedAt(now);
        return new Outcome<>(assembler.assemble(session,
                lineMapper.selectBySession(session.getId())), false);
    }

    // ==================================================================
    // 内部
    // ==================================================================

    /** 按 id 取会话，不存在或已过期一律 404 */
    CheckoutSession requireSession(String sessionId) {
        CheckoutSession session = sessionId == null ? null : sessionMapper.selectById(sessionId);
        if (session == null || session.expired(TimeUtils.nowMillis())) {
            throw new AgentApiException(AgentErrorCode.SESSION_NOT_FOUND,
                    "结算会话 " + sessionId + " 不存在或已过期", null);
        }
        return session;
    }

    CheckoutSession findByCreateKey(String key) {
        if (key == null) {
            return null;
        }
        return sessionMapper.selectOne(Wrappers.<CheckoutSession>lambdaQuery()
                .eq(CheckoutSession::getCreateKey, key)
                .last("limit 1"));
    }

    /** 同一请求重放：指纹不一致说明「同键不同请求」，拒绝，避免误用旧结果 */
    private Outcome<SessionResponse> replay(CheckoutSession session, String fingerprint) {
        if (session.getCreateHash() != null && !session.getCreateHash().equals(fingerprint)) {
            throw new AgentApiException(AgentErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "该请求键已用于另一份明细，请换一个 Idempotency-Key 重新创建会话",
                    "$header.Idempotency-Key");
        }
        return new Outcome<>(assembler.assemble(session,
                lineMapper.selectBySession(session.getId())), true);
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

    private String normalizeCurrency(String currency) {
        String value = currency == null || currency.isBlank() ? "CNY" : currency.trim().toUpperCase();
        if (!"CNY".equals(value)) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "本商城仅支持 CNY 结算", "$.currency");
        }
        return value;
    }

    private static long totalOf(List<ResolvedLine> lines) {
        long total = 0;
        for (ResolvedLine line : lines) {
            total += line.lineTotal();
        }
        return total;
    }

    private void insertLines(String sessionId, List<ResolvedLine> lines, long now) {
        for (CheckoutLine line : toEntities(sessionId, lines, now)) {
            lineMapper.insert(line);
        }
    }

    private static List<CheckoutLine> toEntities(String sessionId, List<ResolvedLine> lines, long now) {
        return lines.stream().map(resolved -> {
            CheckoutLine line = new CheckoutLine();
            line.setSessionId(sessionId);
            line.setProductId(resolved.productId());
            line.setProductName(resolved.name());
            line.setQuantity(resolved.quantity());
            line.setUnitPriceCents(resolved.unitPriceCents());
            line.setCreatedAt(now);
            return line;
        }).toList();
    }

    /**
     * 创建请求的指纹：平台买家标识（手机号优先）+ 币种 + 明细（商品与数量，按请求顺序）。
     *
     * <p>不包含本地 buyerId：创建阶段还没解析商城账号。同一平台买家（手机号一致）的
     * 同明细请求，指纹相同；换了手机号或明细则视为「同键不同请求」。</p>
     */
    private static String fingerprint(String platformBuyerId, String phone,
                                      String currency, List<ResolvedLine> lines) {
        String identity = !phone.isEmpty() ? "phone:" + phone : "pid:" + platformBuyerId;
        StringBuilder builder = new StringBuilder()
                .append(identity).append('|').append(currency).append('|');
        for (ResolvedLine line : lines) {
            builder.append(line.productId()).append('x').append(line.quantity()).append(',');
        }
        return sha256(builder.toString());
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            // JDK 一定带 SHA-256，走不到这里
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    /** 会话 id：{@code cs_20261213_1a2b3c4d}。日期在前便于按天排查 */
    private String newSessionId(long now) {
        StringBuilder suffix = new StringBuilder(8);
        for (int i = 0; i < 8; i++) {
            suffix.append(HEX[random.nextInt(HEX.length)]);
        }
        return ID_PREFIX + LocalDate.now().format(DAY) + "_" + suffix;
    }

    /**
     * 服务结果：值 + 是否为重放。
     *
     * <p>重放需要给响应加 {@code Idempotent-Replayed: true} 头，所以把标志带到控制器，
     * 而不是在服务里直接改 HTTP 响应。</p>
     */
    public record Outcome<T>(T value, boolean replayed) {
    }
}
