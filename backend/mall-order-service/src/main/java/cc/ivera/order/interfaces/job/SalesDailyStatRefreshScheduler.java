package cc.ivera.order.interfaces.job;

import cc.ivera.order.application.SalesDailyStatRefreshService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 销售统计 CQRS 日聚合宽表定时刷新任务（默认关闭，生产通过 mall.sales-stats.daily-refresh.enabled=true 开启）。
 */
@Component
@ConditionalOnProperty(name = "mall.sales-stats.daily-refresh.enabled", havingValue = "true")
@Slf4j
public class SalesDailyStatRefreshScheduler {

    private final SalesDailyStatRefreshService refreshService;

    public SalesDailyStatRefreshScheduler(SalesDailyStatRefreshService refreshService) {
        this.refreshService = refreshService;
    }

    @Scheduled(cron = "${mall.sales-stats.daily-refresh.cron:0 15 1 * * ?}", zone = "Asia/Shanghai")
    public void refreshYesterday() {
        try {
            refreshService.refreshForDate(null);
        } catch (Exception e) {
            log.error("销售统计 CQRS 日聚合宽表定时刷新失败", e);
        }
    }
}
