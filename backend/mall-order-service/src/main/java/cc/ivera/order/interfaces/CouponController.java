package cc.ivera.order.interfaces;

import cc.ivera.order.application.CouponService;
import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;
import cc.ivera.shared.security.AuthContext;
import cc.ivera.shared.web.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/coupons")
@CrossOrigin
@Tag(name = "用户优惠券API")
public class CouponController {

    private final CouponService couponService;

    public CouponController(CouponService couponService) {
        this.couponService = couponService;
    }

    @Operation(summary = "可领取优惠券模板列表（公开浏览）")
    @GetMapping("/templates")
    public R<List<CouponTemplate>> claimableTemplates() {
        return R.ok(couponService.listClaimableTemplates());
    }

    @Operation(summary = "领取优惠券")
    @PostMapping("/{templateId}/claim")
    public R<UserCoupon> claim(@PathVariable Long templateId) {
        return R.ok(couponService.claimCoupon(AuthContext.userId(), templateId)).setMessage("领券成功");
    }

    @Operation(summary = "我的优惠券列表")
    @GetMapping("/mine")
    public R<List<UserCoupon>> mine(@RequestParam(value = "status", required = false) String status) {
        return R.ok(couponService.listMyCoupons(AuthContext.userId(), status));
    }
}
