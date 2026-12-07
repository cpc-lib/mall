package cc.ivera.bill.interfaces.job;

import cc.ivera.bill.application.MultiChannelAutoReconcileService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 每日 T+1 自动拉单对账定时任务（默认关闭，生产通过 {@code mall.reconcile.auto-pull.enabled=true} 开启）。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "mall.reconcile.auto-pull.enabled", havingValue = "true")
@Slf4j
public class DailyAutoReconcileScheduler {

    private final MultiChannelAutoReconcileService autoReconcileService;

    public DailyAutoReconcileScheduler(MultiChannelAutoReconcileService autoReconcileService) {
        this.autoReconcileService = autoReconcileService;
    }

    @Scheduled(cron = "${mall.reconcile.auto-pull.cron:0 0 3 * * ?}", zone = "Asia/Shanghai")
    public void runDaily() {
        log.info("开始执行每日 T+1 多渠道自动拉单对账...");
        autoReconcileService.runForYesterday();
    }
}
