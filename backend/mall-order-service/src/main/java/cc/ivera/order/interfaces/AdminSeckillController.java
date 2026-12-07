package cc.ivera.order.interfaces;

import cc.ivera.order.application.SeckillService;
import cc.ivera.order.application.dto.CreateSeckillActivityRequest;
import cc.ivera.order.domain.model.SeckillActivity;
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
@RequestMapping("/api/admin/seckill")
@CrossOrigin
@Tag(name = "管理员秒杀API")
public class AdminSeckillController {

    private final SeckillService seckillService;

    public AdminSeckillController(SeckillService seckillService) {
        this.seckillService = seckillService;
    }

    @Operation(summary = "秒杀活动列表（分页）")
    @GetMapping
    public R<PageVO<SeckillActivity>> list(
        @RequestParam(value = "status", required = false) String status,
        @RequestParam(value = "page", defaultValue = "1") int page,
        @RequestParam(value = "size", defaultValue = "20") int size) {
        return R.ok(seckillService.listActivitiesAdmin(status, page, size));
    }

    @Operation(summary = "新增秒杀活动")
    @PostMapping
    public R<SeckillActivity> create(@Valid @RequestBody CreateSeckillActivityRequest request) {
        return R.ok(seckillService.createActivity(request)).setMessage("秒杀活动创建成功");
    }

    @Operation(summary = "启用/停用秒杀活动")
    @PutMapping("/{id}/status")
    public R<?> updateStatus(@PathVariable Long id, @RequestParam String status) {
        seckillService.updateActivityStatus(id, status);
        return R.ok().setMessage("状态更新成功");
    }

    @Operation(summary = "动态追加秒杀配额（校验不超过物理可用库存并同步预热 Redis 闸门）")
    @PostMapping("/{id}/add-stock")
    public R<SeckillActivity> addStock(@PathVariable Long id, @RequestParam int delta) {
        return R.ok(seckillService.addActivityStock(id, delta)).setMessage("秒杀配额追加成功");
    }
}
