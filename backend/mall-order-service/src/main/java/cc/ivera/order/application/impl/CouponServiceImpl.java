package cc.ivera.order.application.impl;

import cc.ivera.order.application.CouponService;
import cc.ivera.order.application.dto.CreateCouponTemplateRequest;
import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;
import cc.ivera.order.domain.policy.CouponPolicy;
import cc.ivera.order.domain.repository.CouponRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import cc.ivera.shared.web.PageVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.List;

@Service
public class CouponServiceImpl implements CouponService {

    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final CouponRepository couponRepository;
    private final DistributedLockTemplate distributedLockTemplate;
    private final TransactionTemplate transactionTemplate;

    public CouponServiceImpl(CouponRepository couponRepository,
                             DistributedLockTemplate distributedLockTemplate,
                             TransactionTemplate transactionTemplate) {
        this.couponRepository = couponRepository;
        this.distributedLockTemplate = distributedLockTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public CouponTemplate createTemplate(CreateCouponTemplateRequest req) {
        if (!CouponPolicy.TYPE_FULL_REDUCTION.equals(req.getCouponType())
            && !CouponPolicy.TYPE_DISCOUNT.equals(req.getCouponType())) {
            throw new BizException("优惠券类型仅支持 FULL_REDUCTION 或 DISCOUNT");
        }
        if (CouponPolicy.TYPE_FULL_REDUCTION.equals(req.getCouponType())
            && (req.getDiscountAmount() == null || req.getDiscountAmount() <= 0)) {
            throw new BizException("满减券的满减金额必须大于 0");
        }
        if (CouponPolicy.TYPE_DISCOUNT.equals(req.getCouponType())
            && (req.getDiscountRate() == null || req.getDiscountRate() <= 0 || req.getDiscountRate() >= 100)) {
            throw new BizException("折扣券折扣率须在 1~99 之间（如 85 表示 8.5 折）");
        }
        Date start = parseTime(req.getStartTime(), false, "生效时间");
        Date end = parseTime(req.getEndTime(), true, "失效时间");
        if (start.after(end)) {
            throw new BizException("生效时间不能晚于失效时间");
        }
        String code = req.getCode().trim().toUpperCase();
        if (couponRepository.findTemplateByCode(code) != null) {
            throw new BizException("优惠券编码已存在：" + code);
        }

        CouponTemplate tpl = new CouponTemplate();
        tpl.setCode(code);
        tpl.setName(req.getName().trim());
        tpl.setCouponType(req.getCouponType());
        tpl.setMinOrderAmount(req.getMinOrderAmount() == null ? 0 : req.getMinOrderAmount());
        tpl.setDiscountAmount(req.getDiscountAmount() == null ? 0 : req.getDiscountAmount());
        tpl.setDiscountRate(req.getDiscountRate() == null ? 100 : req.getDiscountRate());
        tpl.setMaxDiscountAmount(req.getMaxDiscountAmount());
        tpl.setTotalQuota(req.getTotalQuota());
        tpl.setClaimedCount(0);
        tpl.setPerUserLimit(req.getPerUserLimit() == null ? 1 : req.getPerUserLimit());
        String scopeType = StringUtils.hasText(req.getScopeType())
            ? req.getScopeType().trim().toUpperCase()
            : CouponPolicy.SCOPE_ALL;
        if (!CouponPolicy.SCOPE_ALL.equals(scopeType)
            && !CouponPolicy.SCOPE_PRODUCT.equals(scopeType)
            && !CouponPolicy.SCOPE_CATEGORY.equals(scopeType)) {
            throw new BizException("优惠券适用范围仅支持 ALL、PRODUCT 或 CATEGORY");
        }
        if (CouponPolicy.SCOPE_PRODUCT.equals(scopeType) && !StringUtils.hasText(req.getScopeIds())) {
            throw new BizException("指定商品优惠券必须填写适用的商品/SPU ID 列表");
        }
        if (CouponPolicy.SCOPE_CATEGORY.equals(scopeType) && !StringUtils.hasText(req.getScopeIds())) {
            throw new BizException("指定品类优惠券必须填写适用的品类名称列表");
        }
        tpl.setScopeType(scopeType);
        tpl.setScopeIds(CouponPolicy.SCOPE_ALL.equals(scopeType) ? null : req.getScopeIds().trim());
        tpl.setStartTime(start);
        tpl.setEndTime(end);
        tpl.setStatus("ENABLED");
        couponRepository.saveTemplate(tpl);
        return tpl;
    }

    @Override
    public PageVO<CouponTemplate> listTemplatesAdmin(String status, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        long total = couponRepository.countTemplates(status);
        List<CouponTemplate> records = total == 0L
            ? List.of()
            : couponRepository.listTemplatesPage(status, safeSize, (long) (safePage - 1) * safeSize);
        PageVO<CouponTemplate> vo = new PageVO<>();
        vo.setTotal(total);
        vo.setPage(safePage);
        vo.setSize(safeSize);
        vo.setRecords(records);
        return vo;
    }

    @Override
    public void updateTemplateStatus(Long id, String status) {
        if (!"ENABLED".equals(status) && !"DISABLED".equals(status)) {
            throw new BizException("状态仅支持 ENABLED 或 DISABLED");
        }
        if (couponRepository.updateTemplateStatus(id, status) <= 0) {
            throw new BizException("优惠券模板不存在");
        }
    }

    @Override
    public List<CouponTemplate> listClaimableTemplates() {
        return couponRepository.listClaimableTemplates(new Date());
    }

    @Override
    public UserCoupon claimCoupon(Long userId, Long templateId) {
        if (userId == null || templateId == null) {
            throw new BizException("参数不能为空");
        }
        return distributedLockTemplate.execute("coupon:claim:" + templateId + ":" + userId, 3000L, () ->
            transactionTemplate.execute(status -> {
                CouponTemplate tpl = couponRepository.findTemplateById(templateId);
                if (tpl == null) {
                    throw new BizException("优惠券不存在");
                }
                Date now = new Date();
                if (!"ENABLED".equals(tpl.getStatus())) {
                    throw new BizException("优惠券已下架");
                }
                if (tpl.getStartTime() != null && now.before(tpl.getStartTime())) {
                    throw new BizException("优惠券尚未开始领取");
                }
                if (tpl.getEndTime() != null && now.after(tpl.getEndTime())) {
                    throw new BizException("优惠券已过领取时间");
                }
                long claimed = couponRepository.countUserClaimedByTemplate(userId, templateId);
                int limit = tpl.getPerUserLimit() == null ? 1 : tpl.getPerUserLimit();
                if (claimed >= limit) {
                    throw new BizException("您已达到该优惠券限领上限（每人限领 " + limit + " 张）");
                }
                if (couponRepository.casIncrementClaimedCount(templateId) <= 0) {
                    throw new BizException("优惠券已被领完");
                }

                UserCoupon uc = new UserCoupon();
                uc.setTemplateId(tpl.getId());
                uc.setUserId(userId);
                uc.setCouponName(tpl.getName());
                uc.setCouponType(tpl.getCouponType());
                uc.setMinOrderAmount(tpl.getMinOrderAmount());
                uc.setDiscountAmount(tpl.getDiscountAmount());
                uc.setDiscountRate(tpl.getDiscountRate());
                uc.setMaxDiscountAmount(tpl.getMaxDiscountAmount());
                uc.setScopeType(StringUtils.hasText(tpl.getScopeType()) ? tpl.getScopeType() : CouponPolicy.SCOPE_ALL);
                uc.setScopeIds(tpl.getScopeIds());
                uc.setStatus("UNUSED");
                uc.setExpireTime(tpl.getEndTime());
                couponRepository.saveUserCoupon(uc);
                return uc;
            })
        );
    }

    @Override
    public List<UserCoupon> listMyCoupons(Long userId, String status) {
        return couponRepository.listUserCoupons(userId, status);
    }

    @Override
    public void releaseByOrderNo(String orderNo) {
        if (StringUtils.hasText(orderNo)) {
            couponRepository.releaseCouponByOrderNo(orderNo);
        }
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
