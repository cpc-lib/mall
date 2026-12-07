package cc.ivera.order.application.impl;

import cc.ivera.api.product.ProductQueryApi;
import cc.ivera.order.application.OrderCloseMessageService;
import cc.ivera.order.application.SeckillOrderMessageService;
import cc.ivera.order.application.SeckillService;
import cc.ivera.order.application.dto.CreateSeckillActivityRequest;
import cc.ivera.order.application.dto.SeckillOrderCreateMessage;
import cc.ivera.order.application.dto.SeckillOrderRequest;
import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.application.vo.SeckillOrderAcceptedVO;
import cc.ivera.order.application.vo.SeckillOrderResultVO;
import cc.ivera.order.domain.gateway.SeckillOrderResultStore;
import cc.ivera.order.domain.gateway.SeckillQuotaGate;
import cc.ivera.order.domain.gateway.SeckillQuotaGate.PreDeductResult;
import cc.ivera.order.domain.model.OrderInfo;
import cc.ivera.order.domain.model.OrderItem;
import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.order.domain.model.SeckillOrder;
import cc.ivera.order.domain.model.SeckillOrderResult;
import cc.ivera.order.domain.policy.SeckillPolicy;
import cc.ivera.order.domain.repository.OrderRepository;
import cc.ivera.order.domain.repository.SeckillRepository;
import cc.ivera.payment.domain.enums.PayType;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.product.application.InventoryService;
import cc.ivera.product.domain.model.Product;
import cc.ivera.product.domain.model.ReserveLine;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.exception.ErrorCode;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import cc.ivera.shared.domain.policy.CurrencyPolicy;
import cc.ivera.shared.infrastructure.util.OrderNoUtils;
import cc.ivera.shared.web.PageVO;
import cc.ivera.user.application.ShippingAddressService;
import cc.ivera.user.domain.model.ShippingAddress;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * 秒杀活动应用服务实现：
 * <ul>
 *   <li>Redis 分布式锁防同用户并发超买 + DB CAS 扣秒杀配额 + 商品服务库存预占（守住库存四桶不变量）</li>
 *   <li>落标准订单与明细，自动登记延迟关单 Outbox，超时未支付自动释放物理库存与秒杀配额</li>
 * </ul>
 */
@Service
@Slf4j
public class SeckillServiceImpl implements SeckillService {

    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SeckillRepository seckillRepository;
    private final OrderRepository orderRepository;
    private final ProductQueryApi productQueryApi;
    private final InventoryService inventoryService;
    private final PaymentConfigGateway paymentConfigGateway;
    private final ShippingAddressService shippingAddressService;
    private final OrderCloseMessageService orderCloseMessageService;
    private final DistributedLockTemplate distributedLockTemplate;
    private final TransactionTemplate transactionTemplate;
    private final SeckillOrderResultStore seckillOrderResultStore;
    private final SeckillOrderMessageService seckillOrderMessageService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SeckillQuotaGate seckillQuotaGate;

    @Value("${payment.order.expire-minutes:3}")
    private long orderExpireMinutes = 3L;

    @Value("${seckill.async-order.enabled:true}")
    private boolean asyncOrderEnabled = true;

    public SeckillServiceImpl(SeckillRepository seckillRepository,
                              OrderRepository orderRepository,
                              ProductQueryApi productQueryApi,
                              InventoryService inventoryService,
                              PaymentConfigGateway paymentConfigGateway,
                              ShippingAddressService shippingAddressService,
                              OrderCloseMessageService orderCloseMessageService,
                              DistributedLockTemplate distributedLockTemplate,
                              TransactionTemplate transactionTemplate,
                              SeckillOrderResultStore seckillOrderResultStore,
                              SeckillOrderMessageService seckillOrderMessageService) {
        this.seckillRepository = seckillRepository;
        this.orderRepository = orderRepository;
        this.productQueryApi = productQueryApi;
        this.inventoryService = inventoryService;
        this.paymentConfigGateway = paymentConfigGateway;
        this.shippingAddressService = shippingAddressService;
        this.orderCloseMessageService = orderCloseMessageService;
        this.distributedLockTemplate = distributedLockTemplate;
        this.transactionTemplate = transactionTemplate;
        this.seckillOrderResultStore = seckillOrderResultStore;
        this.seckillOrderMessageService = seckillOrderMessageService;
    }

    @Override
    public SeckillActivity createActivity(CreateSeckillActivityRequest req) {
        Product product = productQueryApi.findById(req.getProductId());
        if (product == null) {
            throw new BizException("商品 SKU 不存在：" + req.getProductId());
        }
        Date start = parseTime(req.getStartTime(), false, "开始时间");
        Date end = parseTime(req.getEndTime(), true, "结束时间");
        if (start.after(end)) {
            throw new BizException("开始时间不能晚于结束时间");
        }
        if (req.getSeckillPrice() > product.getPrice()) {
            throw new BizException("秒杀价不能高于商品原价");
        }
        int physicalAvailable = product.getStock() == null ? 0 : product.getStock();
        if (req.getSeckillStock() > physicalAvailable) {
            throw new BizException("秒杀配额不能超出商品当前可用库存（可用：" + physicalAvailable + "）");
        }

        SeckillActivity act = new SeckillActivity();
        act.setTitle(req.getTitle().trim());
        act.setProductId(product.getId());
        act.setProductTitle(product.getTitle());
        act.setSkuSpecText(product.getSpecText());
        act.setOriginalPrice(product.getPrice());
        act.setSeckillPrice(req.getSeckillPrice());
        act.setSeckillStock(req.getSeckillStock());
        act.setAvailableStock(req.getSeckillStock());
        act.setSoldCount(0);
        act.setPerUserLimit(req.getPerUserLimit() == null ? 1 : req.getPerUserLimit());
        act.setStartTime(start);
        act.setEndTime(end);
        act.setStatus("ENABLED");
        seckillRepository.saveActivity(act);
        if (seckillQuotaGate != null) {
            seckillQuotaGate.warmUpStock(act.getId(), act.getAvailableStock());
        }
        return act;
    }

    @Override
    public PageVO<SeckillActivity> listActivitiesAdmin(String status, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        long total = seckillRepository.countActivities(status);
        List<SeckillActivity> records = total == 0L
            ? List.of()
            : seckillRepository.listActivitiesPage(status, safeSize, (long) (safePage - 1) * safeSize);
        PageVO<SeckillActivity> vo = new PageVO<>();
        vo.setTotal(total);
        vo.setPage(safePage);
        vo.setSize(safeSize);
        vo.setRecords(records);
        return vo;
    }

    @Override
    public void updateActivityStatus(Long id, String status) {
        if (!"ENABLED".equals(status) && !"DISABLED".equals(status)) {
            throw new BizException("状态仅支持 ENABLED 或 DISABLED");
        }
        if (seckillRepository.updateActivityStatus(id, status) <= 0) {
            throw new BizException("秒杀活动不存在");
        }
    }

    @Override
    public SeckillActivity addActivityStock(Long id, int delta) {
        if (id == null || delta <= 0) {
            throw new BizException("追加秒杀配额必须大于 0");
        }
        SeckillActivity act = seckillRepository.findActivityById(id);
        if (act == null) {
            throw new BizException("秒杀活动不存在");
        }
        Product product = productQueryApi.findById(act.getProductId());
        int physicalAvailable = product == null || product.getStock() == null ? 0 : product.getStock();
        int afterAvailable = (act.getAvailableStock() == null ? 0 : act.getAvailableStock()) + delta;
        if (afterAvailable > physicalAvailable) {
            throw new BizException("追加后可用秒杀配额（" + afterAvailable + "）不能超出商品当前物理可用库存（" + physicalAvailable + "）");
        }
        seckillRepository.addActivityStock(id, delta);
        SeckillActivity updated = seckillRepository.findActivityById(id);
        if (seckillQuotaGate != null && updated != null && updated.getAvailableStock() != null) {
            seckillQuotaGate.warmUpStock(id, updated.getAvailableStock());
        }
        return updated;
    }

    @Override
    public List<SeckillActivity> listEnabledActivities() {
        return seckillRepository.listEnabledActivities();
    }

    @Override
    public SeckillOrderAcceptedVO placeSeckillOrder(Long userId, Long activityId, SeckillOrderRequest req) {
        if (userId == null || activityId == null) {
            throw new BizException("参数不能为空");
        }
        int qty = req.getQuantity() == null ? 1 : req.getQuantity();
        String channelCode = resolveChannelCode(req.getPaymentType());
        PaymentAppConfig payConfig = req.getPaymentAppId() == null
            ? paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(channelCode)
            : paymentConfigGateway.getRequiredAppConfig(req.getPaymentAppId());
        if (payConfig.isDeprecated()) {
            throw new BizException("该支付渠道已废弃，请选择 Stripe / Apple Pay / Google Pay / PayPal");
        }

        SeckillActivity preview = seckillRepository.findActivityById(activityId);
        if (preview == null) {
            throw new BizException("秒杀活动不存在");
        }
        String previewWindowErr = SeckillPolicy.checkActivityWindow(
            preview.getStatus(), preview.getStartTime(), preview.getEndTime(), new Date());
        if (previewWindowErr != null) {
            throw new BizException(previewWindowErr);
        }

        // 高并发前置闸门：Redis Lua 原子限购校验 + 配额预扣，99% 无效流量不进入 DB 与 Feign
        boolean redisPreDeducted = preDeductQuota(activityId, userId, qty, preview);

        if (!asyncOrderEnabled) {
            // 开关关闭时回退旧同步建单逻辑，保证可回滚
            try {
                OrderDetailVO detail = doCreateSeckillOrder(userId, activityId, req);
                return accepted(newRequestId(), SeckillOrderResult.STATUS_SUCCESS, detail.getOrder().getOrderNo(), null);
            } catch (RuntimeException e) {
                rollbackPreDeduct(redisPreDeducted, activityId, userId, qty);
                throw e;
            }
        }

        String requestId = newRequestId();
        try {
            seckillOrderResultStore.markQueued(requestId, userId);
            seckillOrderMessageService.sendCreateMessage(
                buildCreateMessage(requestId, userId, activityId, qty, redisPreDeducted, req));
        } catch (RuntimeException e) {
            rollbackPreDeduct(redisPreDeducted, activityId, userId, qty);
            try {
                seckillOrderResultStore.markFailed(requestId, userId, "下单请求投递失败，请重试");
            } catch (Exception markEx) {
                log.error("秒杀下单投递失败后回写结果异常，requestId={}", requestId, markEx);
            }
            throw new BizException("秒杀下单请求繁忙，请稍后重试", e);
        }
        return accepted(requestId, SeckillOrderResult.STATUS_QUEUED, null, null);
    }

    @Override
    public OrderDetailVO doCreateSeckillOrder(Long userId, Long activityId, SeckillOrderRequest req) {
        int qty = req.getQuantity() == null ? 1 : req.getQuantity();
        String channelCode = resolveChannelCode(req.getPaymentType());
        PaymentAppConfig payConfig = req.getPaymentAppId() == null
            ? paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(channelCode)
            : paymentConfigGateway.getRequiredAppConfig(req.getPaymentAppId());
        if (payConfig.isDeprecated()) {
            throw new BizException("该支付渠道已废弃，请选择 Stripe / Apple Pay / Google Pay / PayPal");
        }
        return distributedLockTemplate.execute("seckill:order:" + activityId + ":" + userId, 3000L, () -> {
            SeckillActivity act = seckillRepository.findActivityById(activityId);
            if (act == null) {
                throw new BizException("秒杀活动不存在");
            }
            String windowErr = SeckillPolicy.checkActivityWindow(act.getStatus(), act.getStartTime(), act.getEndTime(), new Date());
            if (windowErr != null) {
                throw new BizException(windowErr);
            }
            int alreadyBought = seckillRepository.sumUserBoughtQty(activityId, userId);
            String quotaErr = SeckillPolicy.checkPurchaseQuota(
                alreadyBought, qty, act.getPerUserLimit() == null ? 1 : act.getPerUserLimit(),
                act.getAvailableStock() == null ? 0 : act.getAvailableStock());
            if (quotaErr != null) {
                throw new BizException(quotaErr);
            }

            String orderNo = OrderNoUtils.getOrderNo();
            Date expireTime = new Date(System.currentTimeMillis() + orderExpireMinutes * 60 * 1000L);

            // 1. 预占真实商品库存（防超卖根闸门，先于落单执行）
            inventoryService.reserveForOrder(orderNo, expireTime, List.of(new ReserveLine(null, act.getProductId(), qty)));

            try {
                // 2. 同事务：CAS 扣秒杀配额 + 写订单/明细/秒杀限购记录
                ShippingAddress addr = req.getAddressId() != null
                    ? shippingAddressService.getById(userId, req.getAddressId())
                    : null;
                int payAmount = SeckillPolicy.calculateSeckillPayAmount(act.getSeckillPrice(), qty);
                int origTotal = Math.multiplyExact(act.getOriginalPrice(), qty);
                int discount = Math.max(0, origTotal - payAmount);

                OrderDetailVO detail = transactionTemplate.execute(status -> {
                    if (seckillRepository.casDeductSeckillStock(activityId, qty) <= 0) {
                        throw new BizException("秒杀库存不足，已抢光");
                    }
                    OrderInfo order = OrderInfo.createNew(
                        "[秒杀] " + (StringUtils.hasText(act.getProductTitle()) ? act.getProductTitle() : act.getTitle()),
                        orderNo, userId, act.getProductId(), payAmount,
                        req.getPaymentType(), payConfig.getAppId(), channelCode, expireTime,
                        addr != null ? addr.getReceiverName() : trimOrDefault(req.getReceiverName(), "模拟收货人"),
                        addr != null ? addr.getReceiverPhone() : trimOrDefault(req.getReceiverPhone(), "13800000000"),
                        addr != null ? addr.getProvince() + addr.getCity() + addr.getDistrict() + addr.getDetail()
                            : trimOrDefault(req.getReceiverAddress(), "模拟地址-请勿发货")
                    );
                    order.setDiscountAmount(discount);
                    order.setCurrency(CurrencyPolicy.resolveForChannel(channelCode, payConfig.getStripeCurrency()));
                    order.setExchangeRate(BigDecimal.ONE);
                    orderRepository.save(order);

                    OrderItem item = OrderItem.createSnapshot(
                        order.getId(), orderNo, null, act.getProductId(),
                        act.getProductTitle(), act.getSkuSpecText(),
                        act.getOriginalPrice(), qty
                    );
                    item.setDiscountAmount(discount);
                    item.setPayAmount(payAmount);
                    orderRepository.saveItem(item);

                    SeckillOrder so = new SeckillOrder();
                    so.setActivityId(activityId);
                    so.setUserId(userId);
                    so.setOrderNo(orderNo);
                    so.setQuantity(qty);
                    so.setSeckillPrice(act.getSeckillPrice());
                    so.setStatus("CREATED");
                    seckillRepository.saveSeckillOrder(so);

                    OrderDetailVO vo = new OrderDetailVO();
                    vo.setOrder(order);
                    vo.setItems(List.of(item));
                    return vo;
                });

                // 投递延迟关单消息（Outbox 兜底）
                orderCloseMessageService.sendCloseOrderMessage(orderNo, req.getPaymentType());
                return detail;
            } catch (RuntimeException e) {
                // 落单失败立即释放已预占物理库存
                try {
                    inventoryService.releaseReservation(orderNo);
                } catch (Exception releaseEx) {
                    log.error("秒杀落单失败后释放预占库存异常，orderNo={}", orderNo, releaseEx);
                }
                throw e;
            }
        });
    }

    @Override
    public SeckillOrderResultVO queryOrderResult(Long userId, String requestId) {
        if (userId == null || !StringUtils.hasText(requestId)) {
            throw new BizException("参数不能为空");
        }
        SeckillOrderResult result = seckillOrderResultStore.get(requestId);
        if (result == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "秒杀下单结果不存在或已过期，请到订单列表查看");
        }
        if (!userId.equals(result.getUserId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权查看该秒杀下单结果");
        }
        SeckillOrderResultVO vo = new SeckillOrderResultVO();
        vo.setStatus(result.getStatus());
        vo.setOrderNo(result.getOrderNo());
        vo.setReason(result.getReason());
        return vo;
    }

    @Override
    public void restoreQuotaOnOrderClose(String orderNo) {
        if (!StringUtils.hasText(orderNo)) {
            return;
        }
        SeckillOrder so = seckillRepository.findSeckillOrderByOrderNo(orderNo);
        if (so != null && "CREATED".equals(so.getStatus())) {
            if (seckillRepository.markSeckillOrderCancelled(orderNo) > 0) {
                seckillRepository.restoreSeckillStock(so.getActivityId(), so.getQuantity());
                if (seckillQuotaGate != null) {
                    seckillQuotaGate.rollbackQuota(so.getActivityId(), so.getUserId(), so.getQuantity());
                }
            }
        }
    }

    private boolean preDeductQuota(Long activityId, Long userId, int qty, SeckillActivity activity) {
        if (seckillQuotaGate == null) {
            return false;
        }
        int limit = activity.getPerUserLimit() == null ? 1 : activity.getPerUserLimit();
        PreDeductResult pre = seckillQuotaGate.tryPreDeduct(activityId, userId, qty, limit);
        if (pre == PreDeductResult.NOT_WARMED_UP) {
            seckillQuotaGate.warmUpStock(activityId, activity.getAvailableStock() == null ? 0 : activity.getAvailableStock());
            pre = seckillQuotaGate.tryPreDeduct(activityId, userId, qty, limit);
        }
        if (pre == PreDeductResult.OUT_OF_STOCK) {
            throw new BizException("秒杀库存不足，已抢光");
        }
        if (pre == PreDeductResult.OVER_LIMIT) {
            throw new BizException("超过每人限购上限（限购 " + limit + " 件）");
        }
        return pre == PreDeductResult.OK;
    }

    private void rollbackPreDeduct(boolean redisPreDeducted, Long activityId, Long userId, int qty) {
        if (redisPreDeducted && seckillQuotaGate != null) {
            seckillQuotaGate.rollbackQuota(activityId, userId, qty);
        }
    }

    private SeckillOrderCreateMessage buildCreateMessage(String requestId, Long userId, Long activityId,
                                                          int qty, boolean preDeducted, SeckillOrderRequest req) {
        SeckillOrderCreateMessage message = new SeckillOrderCreateMessage();
        message.setRequestId(requestId);
        message.setUserId(userId);
        message.setActivityId(activityId);
        message.setQuantity(qty);
        message.setPaymentType(req.getPaymentType());
        message.setPaymentAppId(req.getPaymentAppId());
        message.setAddressId(req.getAddressId());
        message.setReceiverName(req.getReceiverName());
        message.setReceiverPhone(req.getReceiverPhone());
        message.setReceiverAddress(req.getReceiverAddress());
        message.setPreDeducted(preDeducted);
        return message;
    }

    private SeckillOrderAcceptedVO accepted(String requestId, String status, String orderNo, String reason) {
        SeckillOrderAcceptedVO vo = new SeckillOrderAcceptedVO();
        vo.setRequestId(requestId);
        vo.setStatus(status);
        vo.setOrderNo(orderNo);
        vo.setReason(reason);
        return vo;
    }

    private String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String resolveChannelCode(String paymentType) {
        if (PayType.STRIPE.getType().equals(paymentType) || PaymentConfigGateway.CHANNEL_STRIPE.equals(paymentType)) {
            return PaymentConfigGateway.CHANNEL_STRIPE;
        }
        if (PayType.APPLE_PAY.getType().equals(paymentType) || PaymentConfigGateway.CHANNEL_APPLE_PAY.equals(paymentType)) {
            return PaymentConfigGateway.CHANNEL_APPLE_PAY;
        }
        if (PayType.GOOGLE_PAY.getType().equals(paymentType) || PaymentConfigGateway.CHANNEL_GOOGLE_PAY.equals(paymentType)) {
            return PaymentConfigGateway.CHANNEL_GOOGLE_PAY;
        }
        if (PayType.PAYPAL.getType().equals(paymentType) || PaymentConfigGateway.CHANNEL_PAYPAL.equals(paymentType)) {
            return PaymentConfigGateway.CHANNEL_PAYPAL;
        }
        throw new BizException("不支持的支付方式：" + paymentType);
    }

    private String trimOrDefault(String v, String def) {
        return StringUtils.hasText(v) ? v.trim() : def;
    }

    private Date parseTime(String raw, boolean endOfDay, String label) {
        try {
            String text = raw.trim();
            LocalDateTime ldt = text.length() == 10
                ? (endOfDay ? LocalDate.parse(text, DATE_FMT).atTime(LocalTime.of(23, 59, 59))
                : LocalDate.parse(text, DATE_FMT).atStartOfDay())
                : LocalDateTime.parse(text, DATE_TIME_FMT);
            return Date.from(ldt.atZone(ZONE_SHANGHAI).toInstant());
        } catch (DateTimeParseException e) {
            throw new BizException(label + "格式错误，请使用 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
        }
    }
}
