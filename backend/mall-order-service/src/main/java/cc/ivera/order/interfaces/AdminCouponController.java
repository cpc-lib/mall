package cc.ivera.order.interfaces;

import cc.ivera.order.application.CouponService;
import cc.ivera.order.application.dto.CreateCouponTemplateRequest;
import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.shared.web.PageVO;
import cc.ivera.shared.web.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/coupons")
@CrossOrigin
@Tag(name = "管理员优惠券API")
public class AdminCouponController {

    private final CouponService couponService;

    public AdminCouponController(CouponService couponService) {
        this.couponService = couponService;
    }

    @Operation(summary = "优惠券模板列表（分页）")
    @GetMapping
    public R<PageVO<CouponTemplate>> list(
        @RequestParam(value = "status", required = false) String status,
        @RequestParam(value = "page", defaultValue = "1") int page,
        @RequestParam(value = "size", defaultValue = "20") int size) {
        return R.ok(couponService.listTemplatesAdmin(status, page, size));
    }

    @Operation(summary = "新增优惠券模板")
    @PostMapping
    public R<CouponTemplate> create(@Valid @RequestBody CreateCouponTemplateRequest request) {
        return R.ok(couponService.createTemplate(request)).setMessage("优惠券模板创建成功");
    }

    @Operation(summary = "启用/停用优惠券模板")
    @PutMapping("/{id}/status")
    public R<?> updateStatus(@PathVariable Long id, @RequestParam String status) {
        couponService.updateTemplateStatus(id, status);
        return R.ok().setMessage("状态更新成功");
    }
}
