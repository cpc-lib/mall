package cc.ivera.bill.infrastructure.alert;

import cc.ivera.bill.domain.gateway.ReconcileAlertGateway;
import cc.ivera.bill.domain.model.BillReconcileSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 对账不平告警适配器：记录结构化告警日志，并在配置了 {@code mall.reconcile.alert.webhook-url}
 * 时异步推送 JSON 告警到钉钉/企微/飞书/通用 Webhook。
 */
@Component
@Slf4j
public class WebhookReconcileAlertAdapter implements ReconcileAlertGateway {

    private final String webhookUrl;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public WebhookReconcileAlertAdapter(
        @Value("${mall.reconcile.alert.webhook-url:}") String webhookUrl,
        ObjectMapper objectMapper) {
        this.webhookUrl = webhookUrl;
        this.objectMapper = objectMapper;
    }

    @Override
    public void notifyUnbalanced(BillReconcileSummary summary) {
        if (summary == null) {
            return;
        }
        String text = String.format(
            "[对账不平告警] 渠道=%s 日期=%s 批次=%s 差异总数=%d 未处理=%d 渠道净额=%d分 平台净额=%d分",
            summary.getChannelCode(),
            summary.getBillDate(),
            summary.getImportNo(),
            summary.getDiscrepancyCount(),
            summary.getOpenDiscrepancyCount(),
            summary.getChannelNetAmount(),
            summary.getLocalNetAmount()
        );
        log.warn(text);

        if (!StringUtils.hasText(webhookUrl)) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("msgtype", "text");
            payload.put("text", Map.of("content", text));
            payload.put("channelCode", summary.getChannelCode());
            payload.put("billDate", summary.getBillDate());
            payload.put("importNo", summary.getImportNo());
            payload.put("openDiscrepancyCount", summary.getOpenDiscrepancyCount());
            payload.put("channelNetAmount", summary.getChannelNetAmount());
            payload.put("localNetAmount", summary.getLocalNetAmount());

            String json = objectMapper.writeValueAsString(payload);
            HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(webhookUrl.trim()))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                log.warn("对账告警 Webhook 推送失败，status={}, body={}", resp.statusCode(), resp.body());
            }
        } catch (Exception e) {
            log.warn("对账告警 Webhook 推送异常（不影响对账结果），err={}", e.getMessage());
        }
    }
}
