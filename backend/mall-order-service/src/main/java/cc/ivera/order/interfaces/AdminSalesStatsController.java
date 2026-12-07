package cc.ivera.order.interfaces;

import cc.ivera.order.application.SalesDailyStatRefreshService;
import cc.ivera.order.application.SalesStatsService;
import cc.ivera.order.application.vo.ProductSalesStatVO;
import cc.ivera.order.application.vo.SalesStatsOverviewVO;
import cc.ivera.shared.web.PageVO;
import cc.ivera.shared.web.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端销售统计 API：收入总览、月销售额趋势、支付渠道构成、商品成交率/退单率/坏单率排行。
 */
@RestController
@RequestMapping("/api/admin/order/stats")
@CrossOrigin
@Validated
@Tag(name = "管理员销售统计API")
public class AdminSalesStatsController {

    private final SalesStatsService salesStatsService;
    private final SalesDailyStatRefreshService dailyStatRefreshService;

    public AdminSalesStatsController(SalesStatsService salesStatsService,
                                     SalesDailyStatRefreshService dailyStatRefreshService) {
        this.salesStatsService = salesStatsService;
        this.dailyStatRefreshService = dailyStatRefreshService;
    }

    @Operation(summary = "手动触发指定日期的 CQRS 销售统计日宽表刷新（默认刷新昨日）")
    @PostMapping("/refresh-daily")
    public R<java.util.Map<String, Object>> refreshDaily(
        @RequestParam(value = "statDate", required = false) String statDate) {
        return R.ok(dailyStatRefreshService.refreshForDate(statDate)).setMessage("日统计宽表刷新完成");
    }

    @Operation(summary = "销售统计总览（核心收入指标 + 月度销售额趋势 + 支付渠道收入构成）")
    @GetMapping("/overview")
    public R<SalesStatsOverviewVO> overview(
        @RequestParam(value = "startTime", required = false) String startTime,
        @RequestParam(value = "endTime", required = false) String endTime,
        @RequestParam(value = "months", required = false, defaultValue = "12") Integer months) {
        return R.ok(salesStatsService.getOverview(startTime, endTime, months));
    }

    @Operation(summary = "商品销售统计排行（成交率/退单率/坏单率/销售额/净收入，分页）")
    @GetMapping("/products")
    public R<PageVO<ProductSalesStatVO>> products(
        @RequestParam(value = "startTime", required = false) String startTime,
        @RequestParam(value = "endTime", required = false) String endTime,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "sortBy", required = false, defaultValue = "grossRevenue") String sortBy,
        @RequestParam(value = "page", defaultValue = "1") int page,
        @RequestParam(value = "size", defaultValue = "20") int size) {
        return R.ok(salesStatsService.listProductStats(startTime, endTime, keyword, sortBy, page, size));
    }
}
