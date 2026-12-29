package com.onedata.portal.service;

import cn.hutool.crypto.SecureUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.portal.exception.BusinessException;
import com.onedata.portal.service.AlertSender.Target;
import java.net.*;
import java.util.*;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.*;
import org.springframework.http.*;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class AlertSenderTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final AlertSender sender = new AlertSender(json, "https://portal.test/") {
        @Override RestClient client(CloseableHttpClient http) { return builder.build(); }
        @Override InetAddress[] lookup(String host) throws UnknownHostException {
            return super.lookup(host.equals("open.feishu.cn") ? "192.0.2.1" : host);
        }
    };
    private final Target hook = new Target("WEBHOOK", "https://192.0.2.2/path-token", "secret-key",
            Map.of("Authorization", "auth-token"));
    private final Target bot = new Target("FEISHU", "https://open.feishu.cn/open-apis/bot/v2/hook/bot-token",
            "secret-key", Map.of());

    @Test void webhookSignsExactUtf8BodyAndAccepts204() {
        server.expect(requestTo(hook.url())).andExpect(method(HttpMethod.POST)).andExpect(req -> {
            byte[] body = ((MockClientHttpRequest) req).getBodyAsBytes();
            var event = json.readTree(body);
            assertThat(event.path("event").asText()).isEqualTo("TEST");
            assertThat(event.at("/object/name").asText()).contains("测试");
            assertThat(event.path("url").asText()).isEqualTo("https://portal.test");
            assertThat(req.getHeaders().getFirst("Authorization")).isEqualTo("auth-token");
            assertThat(req.getHeaders().getFirst("X-ODW-Signature")).isEqualTo(
                    "sha256=" + SecureUtil.hmacSha256("secret-key").digestHex(body));
        }).andRespond(withNoContent());
        assertThat(sender.test(hook).success()).isTrue();
        server.verify();
    }

    @Test void signedCardNeedsBusinessSuccess(CapturedOutput output) {
        server.expect(requestTo(bot.url())).andExpect(req -> {
            var body = json.readTree(((MockClientHttpRequest) req).getBodyAsBytes());
            assertThat(body.at("/card/header/title/content").asText()).contains("测试");
            assertThat(body.path("msg_type").asText()).isEqualTo("interactive");
            String key = body.path("timestamp").asText() + "\nsecret-key";
            assertThat(body.path("sign").asText()).isEqualTo(Base64.getEncoder().encodeToString(
                    SecureUtil.hmacSha256(key).digest(new byte[0])));
        }).andRespond(withSuccess("{\"code\":19021,\"msg\":\"raw-error\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(bot.url())).andRespond(withSuccess("{\"code\":0}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(bot.url())).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        var failed = sender.test(bot);
        assertThat(failed.success()).isFalse();
        assertThat(failed.httpStatus()).isEqualTo(200);
        assertThat(failed.businessCode()).isEqualTo(19021);
        assertThat(sender.test(bot).success()).isTrue();
        assertThat(sender.test(bot).success()).isFalse();
        assertThat(output.getAll() + failed).doesNotContain("raw-error", "bot-token", "secret-key");
        server.verify();
    }

    @Test void timeoutAndRedirectAreSafeSingleAttempts(CapturedOutput output) {
        server.expect(requestTo(hook.url())).andRespond(withException(new SocketTimeoutException("raw-timeout")));
        server.expect(requestTo(hook.url())).andRespond(withStatus(HttpStatus.TEMPORARY_REDIRECT));
        var timeout = sender.test(hook);
        assertThat(timeout.reason()).contains("超时");
        assertThat(sender.test(hook).httpStatus()).isEqualTo(307);
        assertThat(output.getAll() + timeout).doesNotContain("raw-timeout", "path-token", "auth-token");
        server.verify();
    }

    @Test void invalidTargetsNeverPost() {
        for (String url : List.of("http://127.0.0.1", "https://127.1", "https://[::1]", "https://169.254.169.254",
                "https://100.100.100.200", "https://user@192.0.2.2", "bad address"))
            assertThatThrownBy(() -> sender.validate(new Target("WEBHOOK", url, null, Map.of())))
                    .isInstanceOf(BusinessException.class).hasMessageNotContaining(url);
        for (String header : List.of("hOsT", "Connection", "Transfer-Encoding", "Content-Length", "X-ODW-Signature", "a:b"))
            assertThatThrownBy(() -> sender.validate(new Target("WEBHOOK", hook.url(), null, Map.of(header, "x"))))
                    .hasMessageContaining("请求头");
        assertThatThrownBy(() -> sender.validate(new Target("WEBHOOK", hook.url(), null, Map.of("X", "a\r\nb"))))
                .hasMessageContaining("请求头");
        assertThatThrownBy(() -> sender.validate(new Target("FEISHU", hook.url(), null, Map.of())))
                .hasMessageContaining("飞书");
    }

    @org.junit.jupiter.api.Test
    void webhookAcceptsPlainHttpButFeishuRequiresHttps() {
        sender.validate(new Target("WEBHOOK", "http://192.0.2.9/hook", null, java.util.Map.of()));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sender.validate(
                new Target("FEISHU", "http://open.feishu.cn/open-apis/bot/v2/hook/bot-token", null, java.util.Map.of())))
                .isInstanceOf(com.onedata.portal.exception.BusinessException.class);
    }
}
