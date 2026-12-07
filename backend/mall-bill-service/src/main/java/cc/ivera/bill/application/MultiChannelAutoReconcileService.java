package cc.ivera.bill.application;

import cc.ivera.bill.domain.gateway.ReconcileAlertGateway;
import cc.ivera.bill.domain.model.BillImport;
import cc.ivera.bill.domain.model.BillReconcileSummary;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多渠道批量自动拉单对账编排器：
 * 供 T+1 凌晨定时任务与管理端一键触发共用；单渠道失败隔离记录，不中断其余渠道；
 * 发现不平账或存在 OPEN 差异时自动通过 {@link ReconcileAlertGateway} 告警。
 */
@Service
@Slf4j
public class MultiChannelAutoReconcileService {

    private static final ZoneId BILL_ZONE = ZoneId.of("Asia/Shanghai");

    private final BillReconcileService billReconcileService;
    private final ReconcileAlertGateway reconcileAlertGateway;
    private final DistributedLockTemplate lockTemplate;
    private final List<String> configuredChannels;

    public MultiChannelAutoReconcileService(
        BillReconcileService billReconcileService,
        ReconcileAlertGateway reconcileAlertGateway,
        DistributedLockTemplate lockTemplate,
        @Value("${mall.reconcile.auto-pull.channels:STRIPE,APPLE_PAY,GOOGLE_PAY,PAYPAL}") String channelsCsv) {
        this.billReconcileService = billReconcileService;
        this.reconcileAlertGateway = reconcileAlertGateway;
        this.lockTemplate = lockTemplate;
        this.configuredChannels = parseChannels(channelsCsv);
    }

    public List<Map<String, Object>> runForYesterday() {
        String yesterday = LocalDate.now(BILL_ZONE).minusDays(1).toString();
        return runForDate(yesterday);
    }

    public List<Map<String, Object>> runForDate(String billDate) {
        String targetDate = StringUtils.hasText(billDate)
            ? billDate.trim()
            : LocalDate.now(BILL_ZONE).minusDays(1).toString();
        return lockTemplate.execute("scheduler:auto-reconcile:" + targetDate, 3000L, () -> {
            List<Map<String, Object>> results = new ArrayList<>();
            for (String channel : configuredChannels) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("channelCode", channel);
                item.put("billDate", targetDate);
                try {
                    BillImport batch = billReconcileService.pullAndReconcile(channel, targetDate);
                    BillReconcileSummary summary = billReconcileService.getSummary(batch.getImportNo());
                    item.put("importNo", batch.getImportNo());
                    item.put("status", batch.getStatus());
                    boolean balanced = Boolean.TRUE.equals(summary.getBalanced());
                    long openCount = summary.getOpenDiscrepancyCount() == null ? 0L : summary.getOpenDiscrepancyCount();
                    item.put("balanced", balanced);
                    item.put("openDiscrepancyCount", openCount);
                    if (!balanced || openCount > 0L) {
                        reconcileAlertGateway.notifyUnbalanced(summary);
                    }
                } catch (Exception e) {
                    log.warn("自动拉单对账单渠道失败（隔离继续），channel={}, billDate={}, err={}",
                        channel, targetDate, e.getMessage());
                    item.put("status", "FAILED");
                    item.put("error", e.getMessage());
                }
                results.add(item);
            }
            return results;
        });
    }

    private List<String> parseChannels(String csv) {
        List<String> list = new ArrayList<>();
        if (StringUtils.hasText(csv)) {
            for (String s : csv.split(",")) {
                if (StringUtils.hasText(s)) {
                    list.add(s.trim().toUpperCase());
                }
            }
        }
        return list;
    }
}
