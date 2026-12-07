package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripePaymentLedgerItem;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeRefundLedgerItem;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证 Stripe 钱包类型取数路径：walletType 必须取自
 * payment_method_details.card.wallet.type（实际使用的钱包），
 * 而非 payment_method_options.card.wallet（请求选项）。
 */
class StripeChannelGatewayImplTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = mock(HttpClient.class);
    private StripeChannelGatewayImpl gateway;
    private PaymentAppConfig config;

    @BeforeEach
    void setUp() {
        gateway = new StripeChannelGatewayImpl(objectMapper, httpClient);
        config = new PaymentAppConfig();
        config.setStripeSecretKey("sk_test_123");
    }

    @SuppressWarnings("unchecked")
    private void mockResponse(String json) throws Exception {
        HttpResponse<String> resp = mock(HttpResponse.class);
        when(resp.statusCode()).thenReturn(200);
        when(resp.body()).thenReturn(json);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(resp);
    }

    @Test
    void listPaymentIntents_extractsWalletTypeFromPaymentMethodDetails() throws Exception {
        String json = """
            {
              "data": [
                {
                  "id": "pi_google",
                  "status": "succeeded",
                  "amount_received": 1000,
                  "created": 1767225600,
                  "payment_method_options": {"card": {"wallet": "auto"}},
                  "payment_method_details": {"card": {"wallet": {"type": "google_pay"}}},
                  "metadata": {"order_no": "O1", "payment_no": "P1"}
                },
                {
                  "id": "pi_card",
                  "status": "succeeded",
                  "amount_received": 2000,
                  "created": 1767225601,
                  "payment_method_options": {"card": {"wallet": "auto"}},
                  "payment_method_details": {"card": {"brand": "visa"}},
                  "metadata": {"order_no": "O2", "payment_no": "P2"}
                }
              ],
              "has_more": false
            }
            """;
        mockResponse(json);

        List<StripePaymentLedgerItem> items = gateway.listPaymentIntentsByTimeRange(config, 0, 9999999999L);

        assertEquals(2, items.size());
        assertEquals("google_pay", items.get(0).walletType());
        assertNull(items.get(1).walletType());
    }

    @Test
    void listRefunds_extractsWalletTypeFromExpandedPaymentIntent() throws Exception {
        String json = """
            {
              "data": [
                {
                  "id": "re_google",
                  "status": "succeeded",
                  "amount": 500,
                  "created": 1767225600,
                  "payment_intent": {
                    "id": "pi_google",
                    "payment_method_details": {"card": {"wallet": {"type": "google_pay"}}}
                  },
                  "metadata": {"refund_no": "R1"}
                },
                {
                  "id": "re_card",
                  "status": "succeeded",
                  "amount": 300,
                  "created": 1767225601,
                  "payment_intent": {
                    "id": "pi_card",
                    "payment_method_details": {"card": {"brand": "visa"}}
                  },
                  "metadata": {"refund_no": "R2"}
                }
              ],
              "has_more": false
            }
            """;
        mockResponse(json);

        List<StripeRefundLedgerItem> items = gateway.listRefundsByTimeRange(config, 0, 9999999999L);

        assertEquals(2, items.size());
        assertEquals("google_pay", items.get(0).walletType());
        assertEquals("pi_google", items.get(0).paymentIntentId());
        assertNull(items.get(1).walletType());
    }
}
