package com.group5.shop.agent.checkout.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.group5.shop.agent.checkout.web.AgentApiException;
import com.group5.shop.agent.checkout.web.AgentErrorCode;
import com.group5.shop.auth.security.PasswordHasher;
import com.group5.shop.buyer.domain.Buyer;
import com.group5.shop.buyer.domain.BuyerMapper;
import com.group5.shop.common.util.TimeUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.List;

/**
 * 智能体下单的买家身份解析（12-15 补充澄清：手机号隐形注册）。
 *
 * <h2>口径</h2>
 * <p>{@code buyer} 只是平台传过来的顾客标识，不是商城账号；身份锚是
 * {@code buyer.phone}。{@code complete} 时：</p>
 * <ol>
 *   <li>手机号已注册 → 订单归属该账号；</li>
 *   <li>手机号未注册 → 自动创建账号（用户名 = 手机号、随机初始密码），订单归属新账号；</li>
 *   <li>两种情形都保证「订单必须归属一个注册账号」。</li>
 * </ol>
 *
 * <h2>为什么不用旧的平台 id 绑定表</h2>
 * <p>旧的 {@code agent_buyer_binding} + 认领页方案是 12-13 在没有手机号字段时定的；
 * 补充澄清改成手机号隐形注册后，绑定不再是下单前置条件。绑定表和认领页保留可用，
 * 但结算链路不再查它，也不再返回 {@code BUYER_NOT_BOUND}。</p>
 *
 * <h2>为什么直接在结算模块里建号</h2>
 * <p>{@code buyer} 表的写者原则上在买家模块；这里只做「补澄清要求的自动建号」，
 * 且不修改买家模块的注册/登录逻辑（手机号 + 验证码登录是另一项 Web 改造）。
 * 随机密码用与买家模块相同的 {@link PasswordHasher} 算法（sha256 + 8 字节盐），
 * 不落明文；顾客之后走 Web 手机号登录/重置密码即可。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Service
public class BuyerIdentityService {

    private static final Logger log = LoggerFactory.getLogger(BuyerIdentityService.class);

    /** 与买家模块注册口径一致：用户名/电话上限 20（用户名为手机号时同样适用） */
    private static final int PHONE_MAX = 20;

    private final BuyerMapper buyerMapper;
    private final PasswordHasher passwordHasher;
    private final SecureRandom random = new SecureRandom();

    public BuyerIdentityService(BuyerMapper buyerMapper, PasswordHasher passwordHasher) {
        this.buyerMapper = buyerMapper;
        this.passwordHasher = passwordHasher;
    }

    /**
     * 按手机号找商城账号；没有就自动建一个（用户名 = 手机号，随机初始密码）。
     *
     * @param rawPhone 请求里的 {@code buyer.phone}
     * @return 订单应归属的本地买家
     * @throws AgentApiException 手机号缺失或格式不可用（400 {@code INVALID_PARAMS}，param 指向 {@code $.buyer.phone}）
     */
    public Buyer resolveOrRegister(String rawPhone) {
        String phone = rawPhone == null ? "" : rawPhone.trim();
        if (phone.isEmpty()) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "缺少买家手机号（buyer.phone），无法确认订单归属的商城账号", "$.buyer.phone");
        }
        if (phone.length() < 2 || phone.length() > PHONE_MAX) {
            throw new AgentApiException(AgentErrorCode.INVALID_PARAMS,
                    "买家手机号长度需在 2~" + PHONE_MAX + " 个字符之间", "$.buyer.phone");
        }

        // 1) 自动建号的账号用户名就是手机号：优先命中它（即使老账号里同号多人，也以它为准）
        Buyer auto = buyerMapper.selectByUsername(phone);
        if (auto != null) {
            return auto;
        }

        // 2) 按 phone 列匹配：老账号可能用户名不是手机号（Web 端注册时用户名自取）
        List<Buyer> byPhone = buyerMapper.selectList(Wrappers.<Buyer>lambdaQuery()
                .eq(Buyer::getPhone, phone)
                .orderByAsc(Buyer::getId));
        if (!byPhone.isEmpty()) {
            if (byPhone.size() > 1) {
                // buyer.phone 在挑战 A 口径下不唯一：明确取最早注册的那个，日志留痕
                log.warn("手机号 {} 命中 {} 个商城账号，按最早注册的账号 id={} 归属订单",
                        maskPhone(phone), byPhone.size(), byPhone.get(0).getId());
            }
            return byPhone.get(0);
        }

        // 3) 未注册 → 隐形注册：用户名 = 手机号，随机初始密码（不打印、不返回）
        Buyer created = registerSilently(phone);
        log.info("智能体下单自动创建商城账号：buyerId={} username={}", created.getId(), created.getUsername());
        return created;
    }

    /** 自动建号；并发下同一手机号同时插入时回读已建好的账号，不抛 500 */
    private Buyer registerSilently(String phone) {
        String password = randomPassword();
        String salt = passwordHasher.newSalt();
        Buyer buyer = new Buyer();
        buyer.setUsername(phone);
        buyer.setSalt(salt);
        buyer.setPasswordHash(passwordHasher.hash(password, salt));
        buyer.setPhone(phone);
        buyer.setDefaultPlace(null);
        buyer.setCreatedAt(TimeUtils.nowMillis());
        try {
            buyerMapper.insert(buyer);
            return buyer;
        } catch (DataIntegrityViolationException ex) {
            Buyer winner = buyerMapper.selectByUsername(phone);
            if (winner != null) {
                return winner;
            }
            throw ex;
        }
    }

    /** 32 位十六进制随机密码：仅用于满足账号密码非空约束，无人知道明文 */
    private String randomPassword() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16));
            hex.append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }

    private static String maskPhone(String phone) {
        if (phone.length() <= 4) {
            return "****";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
