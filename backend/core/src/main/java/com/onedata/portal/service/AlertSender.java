package com.onedata.portal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.dto.portal.AlertChannelModels.Receipt;
import com.onedata.portal.exception.BusinessException;
import java.net.*;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

/** 单次发送。业务重试由投递任务负责，试发不进队列。 */
@Component
public class AlertSender {
    record Target(String type, String url, String secret, Map<String, String> headers) {
        @Override public String toString() { return "AlertTarget"; }
    }

    private static final Set<String> RESERVED = Set.of("host", "connection", "content-length", "content-type",
            "content-encoding", "transfer-encoding", "expect", "te", "trailer", "upgrade", "keep-alive",
            "proxy-authorization", "proxy-connection", "x-odw-signature");
    private final ObjectMapper json;
    private final String base;

    public AlertSender(ObjectMapper json, @Value("${odw.portal-base-url:}") String base) {
        this.json = json;
        this.base = base.trim().replaceFirst("/+$", "");
    }

    String portalUrl() {
        URI uri = parse(base);
        if (uri == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawQuery() != null)
            throw new BusinessException("请先配置有效的 ODW_PORTAL_BASE_URL");
        return base;
    }

    private static URI parse(String value) {
        try {
            URI uri = new URI(value);
            if (uri.getHost() != null && !uri.getHost().contains("%") && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535) return uri;
        } catch (URISyntaxException ignored) { /* 地址可能包含凭据 */ }
        return null;
    }

    InetAddress[] lookup(String host) throws UnknownHostException { return InetAddress.getAllByName(host); }

    InetAddress[] validate(Target target) {
        URI uri = parse(target.url());
        // 飞书只认官方 HTTPS 地址；通用 Webhook 允许 http 和 https（内网系统常只有 http）
        if (uri == null || !("https".equalsIgnoreCase(uri.getScheme())
                || ("WEBHOOK".equals(target.type()) && "http".equalsIgnoreCase(uri.getScheme()))))
            throw new BusinessException("请填写有效的 http(s) 接收地址，不能包含用户信息或片段");
        if ("FEISHU".equals(target.type())) {
            if (!"open.feishu.cn".equalsIgnoreCase(uri.getHost()) || uri.getRawQuery() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || !uri.getRawPath().matches("/open-apis/bot/v2/hook/[A-Za-z0-9_-]+"))
                throw new BusinessException("请填写飞书群机器人的官方 Webhook 地址");
            if (!target.headers().isEmpty()) throw new BusinessException("飞书通道不支持自定义请求头");
        } else if (!"WEBHOOK".equals(target.type())) throw new BusinessException("请选择告警通道类型");
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        target.headers().forEach((k, v) -> {
            if (!k.matches("[a-zA-Z0-9!#$%&'*+.^_`|~-]+") || RESERVED.contains(k.toLowerCase(Locale.ROOT))
                    || !names.add(k) || v == null || !v.matches("[ -~]+"))
                throw new BusinessException("请求头名称或值无效，不能重复或覆盖传输及签名头");
        });
        try {
            InetAddress[] addresses = lookup(uri.getHost());
            for (InetAddress ip : addresses) {
                if (ip.isLoopbackAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress() || ip.isMulticastAddress()
                        || Set.of("100.100.100.200", "fd00:ec2:0:0:0:0:0:254", "168.63.129.16").contains(ip.getHostAddress()))
                    throw new BusinessException("不允许向回环、链路本地或元数据地址发送");
            }
            return addresses;
        } catch (UnknownHostException e) { throw new BusinessException("接收地址域名无法解析"); }
    }

    // 连接只使用本次校验过的地址，保留原域名用于 TLS 校验。
    private CloseableHttpClient transport(InetAddress[] addresses) {
        var pool = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(new SystemDefaultDnsResolver() {
            @Override public InetAddress[] resolve(String host) { return addresses; }
        }).setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(3))
                .setSocketTimeout(Timeout.ofSeconds(5)).build()).build();
        return HttpClients.custom().setConnectionManager(pool).disableRedirectHandling().disableAutomaticRetries()
                .disableCookieManagement().build();
    }

    RestClient client(CloseableHttpClient http) {
        return RestClient.builder().requestFactory(new HttpComponentsClientHttpRequestFactory(http)).build();
    }

    Receipt test(Target target) {
        String url = portalUrl();
        String title = "OpenDataWorks 告警测试消息";
        return send(target, Map.of("event", "TEST", "space", "平台", "object", Map.of("type", "TEST", "name", title),
                        "occurredAt", OffsetDateTime.now().toString(), "url", url),
                Map.of("header", Map.of("title", Map.of("tag", "plain_text", "content", title)),
                        "elements", List.of(Map.of("tag", "div", "text", Map.of("tag", "plain_text", "content", url)))));
    }

    Receipt send(Target target, Map<String, Object> event, Map<String, Object> card) {
        long start = System.nanoTime();
        boolean feishu = "FEISHU".equals(target.type());
        InetAddress[] addresses = validate(target);
        try (var http = transport(addresses)) {
            var request = client(http).post().uri(URI.create(target.url())).contentType(MediaType.APPLICATION_JSON);
            Map<String, Object> payload = event;
            if (feishu) {
                payload = new HashMap<>(Map.of("msg_type", "interactive", "card", card));
                if (target.secret() != null) {
                    String ts = Long.toString(Instant.now().getEpochSecond());
                    payload.put("timestamp", ts);
                    payload.put("sign", Base64.getEncoder().encodeToString(hmac(ts + "\n" + target.secret(), new byte[0])));
                }
            }
            byte[] body = json.writeValueAsBytes(payload);
            target.headers().forEach((k, v) -> request.header(k, v));
            if (!feishu && target.secret() != null)
                request.header("X-ODW-Signature", "sha256=" + HexFormat.of().formatHex(hmac(target.secret(), body)));
            return request.body(body).exchange((req, res) -> {
                int status = res.getStatusCode().value();
                String reason = res.getStatusCode().is2xxSuccessful() ? null : "HTTP " + status;
                Integer code = null;
                if (feishu) {
                    byte[] bytes = res.getBody().readNBytes(16385);
                    try {
                        var node = json.readTree(bytes).path("code");
                        if (bytes.length <= 16384 && node.isIntegralNumber() && node.canConvertToInt()) code = node.intValue();
                    } catch (java.io.IOException ignored) { /* 不透传响应 */ }
                    if (reason == null && !Integer.valueOf(0).equals(code))
                        reason = code == null ? "飞书响应格式错误" : "飞书返回业务错误";
                }
                return new Receipt(reason == null, status, code, NANOSECONDS.toMillis(System.nanoTime() - start), reason);
            });
        } catch (Exception e) {
            Throwable root = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e);
            return new Receipt(false, null, null, NANOSECONDS.toMillis(System.nanoTime() - start),
                    root instanceof SocketTimeoutException ? "发送超时" : "发送失败，请检查接收地址和连接");
        }
    }

    private static byte[] hmac(String key, byte[] body) throws java.security.GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(UTF_8), mac.getAlgorithm()));
        return mac.doFinal(body);
    }
}
