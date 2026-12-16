package com.group5.shop.agent.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.UrlPathHelper;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
final class AgentFilter extends OncePerRequestFilter {
    private static final Pattern KEY = Pattern.compile(
            "(?i)[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");
    private static final int LIMIT = 1024 * 1024;
    private final String secret;
    private final ObjectMapper mapper;
    private final AgentReplay replay;

    AgentFilter(@Value("${agent.api-key:}") String secret, ObjectMapper mapper, AgentReplay replay) {
        this.secret = secret;
        this.mapper = mapper;
        this.replay = replay;
    }

    private static boolean protectedPath(String path) {
        return path.equals(AgentDiscovery.DOCUMENT) || path.startsWith("/api/agent/")
                || path.equals("/carts") || path.startsWith("/carts/")
                || path.equals("/checkout_sessions") || path.startsWith("/checkout_sessions/");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !protectedPath(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        res.setHeader("Cache-Control", "no-store");
        try {
            String auth = req.getHeader("Authorization");
            if (secret.isBlank() || auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)
                    || !MessageDigest.isEqual(bytes(secret), bytes(auth.substring(7)))) {
                res.setHeader("WWW-Authenticate", "Bearer");
                throw new AgentFailure(401, "UNAUTHORIZED", "缺少有效的商城访问密钥", "Authorization");
            }
            if (!AgentDiscovery.VERSION.equals(req.getHeader("API-Version"))) {
                throw AgentFailure.invalid("API-Version", "请使用协议版本 " + AgentDiscovery.VERSION);
            }
            String path = UrlPathHelper.defaultInstance.getPathWithinApplication(req);
            if (path.equals(AgentDiscovery.CHAT) && !"POST".equals(req.getMethod())
                    || path.equals(AgentDiscovery.DOCUMENT) && !"GET".equals(req.getMethod())) {
                throw new AgentFailure(405, "INVALID_PARAMS", "不支持该 HTTP 方法", "method");
            }
            if (!"POST".equals(req.getMethod())) {
                chain.doFilter(req, res);
                return;
            }
            String key = req.getHeader("Idempotency-Key");
            if (key == null || !KEY.matcher(key).matches()) {
                throw AgentFailure.invalid("Idempotency-Key", "POST 请求需要 UUID v4 格式的请求键");
            }
            byte[] body = req.getInputStream().readNBytes(LIMIT + 1);
            if (body.length > LIMIT) throw AgentFailure.invalid("$", "请求体不能超过 1 MiB");
            if (body.length > 0 && !isJson(req.getContentType())) {
                throw new AgentFailure(415, "INVALID_PARAMS", "请求体格式应为 application/json", "Content-Type");
            }
            String route = req.getRequestURI() + "?" + (req.getQueryString() == null ? "" : req.getQueryString());
            var reply = replay.run(key.toLowerCase(Locale.ROOT), digest(route, body),
                    path.equals(AgentDiscovery.CHAT), () -> dispatch(chain, new JsonRequest(req, body), res));
            if (reply.replayed() || orderAlreadyExists(reply)) res.setHeader("Idempotent-Replayed", "true");
            write(res, reply.status(), reply.body());
        } catch (AgentFailure failure) {
            write(res, failure.status, mapper.writeValueAsBytes(failure.error));
        } catch (RuntimeException failure) {
            logger.error("Agent request failed: " + failure.getClass().getSimpleName());
            write(res, 500, mapper.writeValueAsBytes(AgentFailure.internal().error));
        }
    }

    private static AgentReplay.Reply dispatch(FilterChain chain, HttpServletRequest req, HttpServletResponse res) {
        var output = new ContentCachingResponseWrapper(res);
        try {
            chain.doFilter(req, output);
            return new AgentReplay.Reply(output.getStatus(), output.getContentAsByteArray(), false);
        } catch (IOException | ServletException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** 409 ORDER_ALREADY_EXISTS 带回的是已生成的订单，同样属于「未产生新动作」的重放 */
    private static boolean orderAlreadyExists(AgentReplay.Reply reply) {
        return reply.status() == 409
                && new String(reply.body(), StandardCharsets.UTF_8).contains("\"code\":\"ORDER_ALREADY_EXISTS\"");
    }

    private static void write(HttpServletResponse res, int status, byte[] body) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentLength(body.length);
        res.getOutputStream().write(body);
    }

    private static boolean isJson(String type) {
        return type != null && "application/json".equalsIgnoreCase(type.split(";", 2)[0].strip());
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String digest(String route, byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(bytes(route));
            md.update((byte) 0);
            return HexFormat.of().formatHex(md.digest(body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class JsonRequest extends HttpServletRequestWrapper {
        private final byte[] body;
        JsonRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override public ServletInputStream getInputStream() {
            var in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] buf, int off, int len) { return in.read(buf, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
            };
        }

        @Override public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
