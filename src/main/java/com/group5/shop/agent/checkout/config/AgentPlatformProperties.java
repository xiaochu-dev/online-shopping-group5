package com.group5.shop.agent.checkout.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 智能体接入的公共配置（第 6 次迭代）。
 *
 * <p>两个值都放在 {@code shop.agent.*} 下，供三个模块共用：
 * 商品 feed 拼图片地址、结算拼 {@code links} 与订单回跳地址、网关拼发现文档里的入口。
 * 部署后由组长改成隧道/域名地址（协议要求图片与回跳都是顾客浏览器能打开的公网地址）。</p>
 *
 * @author 周到（第 6 次迭代）
 */
@Component
public class AgentPlatformProperties {

    private final String publicBaseUrl;

    private final long checkoutExpireMinutes;

    public AgentPlatformProperties(
            @Value("${shop.agent.public-base-url:http://localhost:8080}") String publicBaseUrl,
            @Value("${shop.agent.checkout.expire-minutes:1440}") long checkoutExpireMinutes) {
        this.publicBaseUrl = trimTrailingSlash(publicBaseUrl);
        this.checkoutExpireMinutes = checkoutExpireMinutes <= 0 ? 1440 : checkoutExpireMinutes;
    }

    /** 公网根地址，结尾不带斜杠 */
    public String publicBaseUrl() {
        return publicBaseUrl;
    }

    /** 结算会话有效期（毫秒） */
    public long checkoutExpireMillis() {
        return checkoutExpireMinutes * 60_000L;
    }

    /** 拼绝对地址：{@code /checkout_sessions/cs_xxx} → {@code https://xxx/checkout_sessions/cs_xxx} */
    public String url(String path) {
        if (path == null || path.isEmpty()) {
            return publicBaseUrl;
        }
        return path.startsWith("/") ? publicBaseUrl + path : publicBaseUrl + "/" + path;
    }

    private static String trimTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
