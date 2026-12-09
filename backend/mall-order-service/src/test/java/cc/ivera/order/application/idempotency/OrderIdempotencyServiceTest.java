package cc.ivera.order.application.idempotency;

import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.domain.enums.OrderRequestStatus;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.order.domain.model.OrderRequest;
import cc.ivera.order.domain.repository.OrderRequestRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class OrderIdempotencyServiceTest {

    private static final String API = "POST:/api/checkout/orders";
    private static final Long USER_ID = 1L;
    private static final Map<String, Object> PAYLOAD = Map.of("paymentType", "Stripe", "paymentAppId", 1L);

    private final OrderRequestRepository repository = mock(OrderRequestRepository.class);
    private final DistributedLockTemplate lockTemplate = mock(DistributedLockTemplate.class);
    private final ObjectMapper objectMapper = new ObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final OrderIdempotencyService service =
        new OrderIdempotencyService(repository, lockTemplate, objectMapper);

    OrderIdempotencyServiceTest() {
        when(lockTemplate.execute(anyString(), anyLong(), any(Supplier.class)))
            .thenAnswer(inv -> ((Supplier<OrderDetailVO>) inv.getArgument(2)).get());
        doAnswer(inv -> {
            inv.getArgument(0, OrderRequest.class).setId(99L);
            return null;
        }).when(repository).insert(any());
    }

    @Test
    void rejectsMissingIdempotencyKey() {
        assertThrows(BizException.class,
            () -> service.execute(USER_ID, API, "  ", PAYLOAD, () -> detail("ORD-1")));
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsOverlongIdempotencyKey() {
        assertThrows(BizException.class,
            () -> service.execute(USER_ID, API, "k".repeat(129), PAYLOAD, () -> detail("ORD-1")));
        verifyNoInteractions(repository);
    }

    @Test
    void firstRequestCreatesOrderAndMarksSuccess() {
        OrderDetailVO result = service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-1"));

        assertEquals("ORD-1", result.getOrder().getOrderNo());
        verify(repository).insert(any(OrderRequest.class));
        verify(repository).markSuccess(eq(99L), eq("ORD-1"), notNull());
        verify(repository, never()).markFailed(anyLong());
    }

    @Test
    void successRecordReplaysStoredResponseWithoutRunningAction() {
        Supplier<OrderDetailVO> action = mockAction();
        OrderRequest stored = stored(OrderRequestStatus.SUCCESS.getType(), "ORD-1", sha(PAYLOAD));
        stored.setResponseBody(json(detail("ORD-1")));
        when(repository.find("K1", USER_ID, API)).thenReturn(stored);

        OrderDetailVO result = service.execute(USER_ID, API, "K1", PAYLOAD, action);

        assertEquals("ORD-1", result.getOrder().getOrderNo());
        verify(action, never()).get();
    }

    @Test
    void processingRecordRejectsRetry() {
        Supplier<OrderDetailVO> action = mockAction();
        when(repository.find("K1", USER_ID, API))
            .thenReturn(stored(OrderRequestStatus.PROCESSING.getType(), null, sha(PAYLOAD)));

        assertThrows(BizException.class, () -> service.execute(USER_ID, API, "K1", PAYLOAD, action));
        verify(action, never()).get();
    }

    @Test
    void failedRecordRetriesAfterCasWins() {
        OrderRequest failed = stored(OrderRequestStatus.FAILED.getType(), null, sha(PAYLOAD));
        when(repository.find("K1", USER_ID, API)).thenReturn(failed);
        when(repository.casFailedToProcessing(99L, failed.getRequestHash())).thenReturn(1);

        OrderDetailVO result = service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-2"));

        assertEquals("ORD-2", result.getOrder().getOrderNo());
        verify(repository).markSuccess(eq(99L), eq("ORD-2"), notNull());
    }

    @Test
    void failedRecordRejectsRetryWhenCasLoses() {
        OrderRequest failed = stored(OrderRequestStatus.FAILED.getType(), null, sha(PAYLOAD));
        when(repository.find("K1", USER_ID, API)).thenReturn(failed);
        when(repository.casFailedToProcessing(99L, failed.getRequestHash())).thenReturn(0);

        assertThrows(BizException.class,
            () -> service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-2")));
        verify(repository, never()).markSuccess(anyLong(), any(), any());
    }

    @Test
    void rejectsSameKeyWithDifferentPayload() {
        when(repository.find("K1", USER_ID, API))
            .thenReturn(stored(OrderRequestStatus.SUCCESS.getType(), "ORD-1", "another-hash"));

        assertThrows(BizException.class,
            () -> service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-2")));
    }

    @Test
    void duplicateInsertReplaysConcurrentSuccess() {
        OrderRequest concurrent = stored(OrderRequestStatus.SUCCESS.getType(), "ORD-1", sha(PAYLOAD));
        concurrent.setResponseBody(json(detail("ORD-1")));
        when(repository.find("K1", USER_ID, API)).thenReturn(null, concurrent);
        doAnswer(inv -> {
            throw new DuplicateKeyException("uk_order_request");
        }).when(repository).insert(any());

        OrderDetailVO result = service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-9"));

        assertEquals("ORD-1", result.getOrder().getOrderNo());
    }

    @Test
    void orderCreatedButResponseFailedIsMarkedSuccessNotFailed() {
        assertThrows(OrderCreatedException.class, () -> service.execute(USER_ID, API, "K1", PAYLOAD, () -> {
            throw new OrderCreatedException("ORD-9", "订单已创建，读取订单详情失败", null);
        }));

        verify(repository).markSuccess(eq(99L), eq("ORD-9"), isNull());
        verify(repository, never()).markFailed(anyLong());
    }

    @Test
    void actionFailureMarksFailed() {
        assertThrows(IllegalStateException.class,
            () -> service.execute(USER_ID, API, "K1", PAYLOAD, () -> {
                throw new IllegalStateException("库存不足");
            }));

        verify(repository).markFailed(99L);
        verify(repository, never()).markSuccess(anyLong(), any(), any());
    }

    @Test
    void markSuccessFailureRetriesAndStillReturnsResult() {
        when(repository.markSuccess(anyLong(), any(), any())).thenThrow(new RuntimeException("db down"));

        OrderDetailVO result = service.execute(USER_ID, API, "K1", PAYLOAD, () -> detail("ORD-1"));

        assertEquals("ORD-1", result.getOrder().getOrderNo());
        verify(repository, times(2)).markSuccess(eq(99L), eq("ORD-1"), notNull());
    }

    private Supplier<OrderDetailVO> mockAction() {
        return (Supplier<OrderDetailVO>) mock(Supplier.class);
    }

    private OrderRequest stored(String status, String orderNo, String hash) {
        OrderRequest record = OrderRequest.processing("K1", USER_ID, API, hash, new java.util.Date());
        record.setId(99L);
        record.setStatus(status);
        record.setOrderNo(orderNo);
        return record;
    }

    private OrderDetailVO detail(String orderNo) {
        OrderInfo order = new OrderInfo();
        order.setOrderNo(orderNo);
        OrderDetailVO vo = new OrderDetailVO();
        vo.setOrder(order);
        vo.setItems(List.of());
        return vo;
    }

    private String json(OrderDetailVO vo) {
        try {
            return objectMapper.writeValueAsString(vo);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String sha(Object payload) {
        try {
            byte[] bytes = objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
