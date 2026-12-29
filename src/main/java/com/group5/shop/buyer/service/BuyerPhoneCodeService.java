package com.group5.shop.buyer.service;

import com.group5.shop.common.exception.BusinessException;
import com.group5.shop.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import java.util.Set;

import java.security.SecureRandom;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 买家手机号登录验证码服务（Agent+ 补充澄清 Web 端配套改造）。
 *
 * <p>课程环境无外部短信通道，采用 6 位一次性随机数字验证码，5 分钟有效、
 * 连续输错 5 次自动失效，校验通过后立即核销，避免重复使用。</p>
 */
@Service
public class BuyerPhoneCodeService {

    private static final Logger log = LoggerFactory.getLogger(BuyerPhoneCodeService.class);

    public static final int CODE_TTL_SECONDS = 300;
    private static final int MAX_ATTEMPTS = 5;
    private static final int PHONE_MIN = 2;
    private static final int PHONE_MAX = 20;

    // 网页演示无法验证手机号持有权。发码和核销均限定到课程专用测试账号。
    public static final String DEMO_PHONE = "10000050006";
    private final Set<String> demoPhones;

    public BuyerPhoneCodeService(@Value("${shop.demo-login-phones:" + DEMO_PHONE + "}") String allowed) {
        demoPhones = Set.of(allowed.split(",", -1));
        if (demoPhones.stream().anyMatch(v -> !v.matches("[0-9]{11}"))) {
            throw new IllegalArgumentException("演示号码配置无效");
        }
    }

    public boolean isReserved(String phone) {
        return phone != null && demoPhones.contains(phone);
    }

    /** 页面展示的专用测试号码：优先原有默认号码，配置替换时取排序后的第一个。 */
    public String preferredDemoPhone() {
        if (demoPhones.contains(DEMO_PHONE)) {
            return DEMO_PHONE;
        }
        return demoPhones.stream().sorted().findFirst().orElse(DEMO_PHONE);
    }

    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>();

    public record IssuedCode(String phone, String code, int expiresInSeconds) {}

    private record Entry(String code, long expiresAt, int failedAttempts) {}

    public synchronized IssuedCode issue(String rawPhone) {
        String phone = normalizePhone(rawPhone);
        long now = System.currentTimeMillis();
        // 清理过期记录，防止长期运行内存增长
        store.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);

        String code = String.format("%06d", random.nextInt(1_000_000));
        store.put(phone, new Entry(code, now + CODE_TTL_SECONDS * 1000L, 0));
        log.info("已生成买家手机登录验证码，phone={}，有效期={}s", maskPhone(phone), CODE_TTL_SECONDS);
        return new IssuedCode(phone, code, CODE_TTL_SECONDS);
    }

    public synchronized void verifyAndConsume(String rawPhone, String rawCode) {
        String phone = normalizePhone(rawPhone);
        String code = rawCode == null ? "" : rawCode.trim();
        if (code.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "请输入验证码");
        }
        long now = System.currentTimeMillis();
        Entry entry = store.get(phone);
        if (entry == null || entry.expiresAt() <= now) {
            store.remove(phone);
            throw new BusinessException(ErrorCode.PARAM_INVALID, "验证码不存在或已过期，请重新获取");
        }
        if (!entry.code().equals(code)) {
            int nextAttempts = entry.failedAttempts() + 1;
            if (nextAttempts >= MAX_ATTEMPTS) {
                store.remove(phone);
                throw new BusinessException(ErrorCode.PARAM_INVALID, "验证码错误次数过多，请重新获取");
            }
            store.put(phone, new Entry(entry.code(), entry.expiresAt(), nextAttempts));
            throw new BusinessException(ErrorCode.PARAM_INVALID, "验证码错误，请核对后重试");
        }
        store.remove(phone);
    }

    public String normalizePhone(String rawPhone) {
        String phone = rawPhone == null ? "" : rawPhone.trim();
        if (phone.length() < PHONE_MIN || phone.length() > PHONE_MAX) {
            throw new BusinessException(ErrorCode.PARAM_INVALID,
                    "手机号长度需在 " + PHONE_MIN + "~" + PHONE_MAX + " 个字符之间");
        }
        if (!isReserved(phone)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "仅限专用测试号码，请用账号密码登录");
        }
        return phone;
    }

    private static String maskPhone(String phone) {
        if (phone.length() <= 4) {
            return "****";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
