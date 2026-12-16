package com.group5.shop.agent.gateway;

import com.group5.shop.agent.checkout.config.AgentPlatformProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.net.URI;
import java.util.*;

@RestController
class AgentDiscovery {
    static final String VERSION = "2026-11-19";
    static final String DOCUMENT = "/.well-known/acp.json";
    static final String CHAT = "/api/agent/chat";
    private final RequestMappingHandlerMapping mappings;
    private final AgentPlatformProperties platform;
    private final boolean chatConfigured;

    AgentDiscovery(@Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings,
                   AgentPlatformProperties platform,
                   @Value("${deepseek.api-key:}") String modelKey) {
        this.chatConfigured = !modelKey.isBlank();
        this.mappings = mappings;
        this.platform = platform;
        URI uri = URI.create(platform.publicBaseUrl());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !("https".equals(uri.getScheme())
                || "http".equals(uri.getScheme()) && Set.of("127.0.0.1", "localhost").contains(uri.getHost()))) {
            throw new IllegalArgumentException("AGENT_PUBLIC_BASE_URL 应为公网 HTTPS 地址或本机调试地址");
        }
    }

    @GetMapping(DOCUMENT)
    Map<String,Object> discover() {
        // 只声明已合入的路由，不能将尚未实现的同学模块登记为可用。
        Set<String> routes = new HashSet<>();
        mappings.getHandlerMethods().keySet().forEach(m -> routes.addAll(m.getPatternValues()));
        Map<String,String> endpoints = new LinkedHashMap<>();
        List<String> services = new ArrayList<>();
        if (routes.contains("/api/agent/feed")) {
            endpoints.put("product_feed", platform.url("/api/agent/feed"));
            services.add("product_feed");
        }
        if (routes.contains("/carts")) {
            endpoints.put("carts", platform.url("/carts"));
            services.add("carts");
        }
        if (routes.contains("/checkout_sessions")) {
            endpoints.put("checkout_sessions", platform.url("/checkout_sessions"));
            services.add("checkout");
        }
        endpoints.put("agent", platform.url(CHAT));
        if (chatConfigured) services.add("agent");
        return Map.of("name", "第5组·在线购物商城", "protocol",
                Map.of("name", "acp", "supported_versions", List.of(VERSION)),
                "transports", List.of("rest"), "capabilities", Map.of("services", services),
                "endpoints", endpoints);
    }
}
