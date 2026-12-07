package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.shared.domain.exception.BizException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.StringJoiner;

/**
 * YunGouOS 独立 HTTP 客户端（不走 Feign），基于 JDK 21 HttpClient 实现表单/查询请求。
 */
@Component
@Slf4j
public class YunGouOsHttpClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public YunGouOsHttpClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    }

    public JsonNode postForm(String url, Map<String, String> params, String actionDesc) {
        String formBody = encodeForm(params);
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
            .build();
        return executeAndParse(request, url, actionDesc);
    }

    public JsonNode getQuery(String url, Map<String, String> params, String actionDesc) {
        String query = encodeForm(params);
        String fullUrl = StringUtils.hasText(query) ? (url + "?" + query) : url;
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(fullUrl))
            .timeout(REQUEST_TIMEOUT)
            .header("Accept", "application/json")
            .GET()
            .build();
        return executeAndParse(request, url, actionDesc);
    }

    private JsonNode executeAndParse(HttpRequest request, String baseUrl, String actionDesc) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int statusCode = response.statusCode();
            String body = response.body() == null ? "" : response.body();
            if (statusCode < 200 || statusCode >= 300) {
                log.warn("YunGouOS {} HTTP 失败，url={}, status={}, body={}", actionDesc, baseUrl, statusCode, body);
                throw new BizException(actionDesc + "失败：渠道返回HTTP " + statusCode);
            }
            JsonNode root = objectMapper.readTree(body);
            int code = root.path("code").asInt(-1);
            if (code != 0) {
                String msg = root.path("msg").asText("未知错误");
                log.warn("YunGouOS {} 业务失败，url={}, code={}, msg={}", actionDesc, baseUrl, code, msg);
                throw new BizException(actionDesc + "失败：" + msg);
            }
            return root;
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(actionDesc + "被中断", e);
        } catch (IOException e) {
            log.error("YunGouOS {} 网络或解析异常，url={}", actionDesc, baseUrl, e);
            throw new BizException(actionDesc + "失败：渠道通信异常", e);
        }
    }

    private String encodeForm(Map<String, String> params) {
        StringJoiner joiner = new StringJoiner("&");
        if (params != null) {
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (entry.getKey() == null || !StringUtils.hasText(entry.getValue())) {
                    continue;
                }
                joiner.add(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                    + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
            }
        }
        return joiner.toString();
    }
}
