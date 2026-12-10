package com.onedata.portal.config;

import com.onedata.portal.config.logging.RequestLoggingFilter;
import org.slf4j.MDC;
import org.springframework.context.annotation.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class RestClientConfiguration {
    @Bean
    RestClient.Builder dolphinRestClientBuilder() {
        return createRestClientBuilder(Duration.ofSeconds(30), Duration.ofSeconds(60));
    }

    @Bean("dataAgentRestClient")
    RestClient dataAgentRestClient(DataAgentProperties properties) {
        int connectSeconds = properties == null ? 5 : Math.max(1, properties.getConnectTimeoutSeconds());
        int readSeconds = properties == null ? 10 : Math.max(1, properties.getReadTimeoutSeconds());
        return dataAgentRestClientBuilder(Duration.ofSeconds(connectSeconds), Duration.ofSeconds(readSeconds))
                .build();
    }

    RestClient.Builder dataAgentRestClientBuilder(Duration connectTimeout, Duration readTimeout) {
        return createRestClientBuilder(connectTimeout, readTimeout);
    }

    private RestClient.Builder createRestClientBuilder(Duration connectTimeout, Duration readTimeout) {
        var client = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .requestFactory(factory)
                // Carry the caller's request id to downstream services; read per
                // request, never baked into a cached client's default headers.
                .requestInterceptor((request, body, execution) -> {
                    String requestId = MDC.get(RequestLoggingFilter.MDC_KEY);
                    if (requestId != null) request.getHeaders().set(RequestLoggingFilter.HEADER, requestId);
                    return execution.execute(request, body);
                });
    }
}
