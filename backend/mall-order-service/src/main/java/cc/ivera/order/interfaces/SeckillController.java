package cc.ivera.order.interfaces;

import cc.ivera.order.application.SeckillService;
import cc.ivera.order.application.dto.SeckillOrderRequest;
import cc.ivera.order.application.vo.SeckillOrderAcceptedVO;
import cc.ivera.order.application.vo.SeckillOrderResultVO;
import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.shared.security.AuthContext;
import cc.ivera.shared.web.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/seckill")
@CrossOrigin
@Tag(name = "用户秒杀API")
public class SeckillController {

    private final SeckillService seckillService;

    public SeckillController(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @Operation(summary = "启用中的秒杀活动列表（公开浏览）")
    @GetMapping("/activities")
    public R<List<SeckillActivity>> activities() {
        return R.ok(seckillService.listEnabledActivities());
    }

    @Operation(summary = "秒杀抢购下单（异步受理）")
    @PostMapping("/{activityId}/order")
    public R<SeckillOrderAcceptedVO> placeOrder(@PathVariable Long activityId,
                                                @Valid @RequestBody SeckillOrderRequest request) {
        return R.ok(seckillService.placeSeckillOrder(AuthContext.userId(), activityId, request))
            .setMessage("抢购请求已受理，正在为您生成订单");
    }

    @Operation(summary = "查询秒杀抢购结果")
    @GetMapping("/order-result/{requestId}")
    public R<SeckillOrderResultVO> orderResult(@PathVariable String requestId) {
        return R.ok(seckillService.queryOrderResult(AuthContext.userId(), requestId));
    }
}
