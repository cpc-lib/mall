package cc.ivera.order.application;

import cc.ivera.order.domain.repository.SalesDailyStatRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.lock.DistributedLockTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 销售统计 CQRS 日聚合读表刷新服务：
 * 供 T+1 凌晨定时任务与管理端手动重算接口共用，使用分布式锁防多实例并发重算。
 */
@Service
@Slf4j
public class SalesDailyStatRefreshService {

    private static final ZoneId STAT_ZONE = ZoneId.of("Asia/Shanghai");

    private final SalesDailyStatRepository repository;
    private final DistributedLockTemplate lockTemplate;

    public SalesDailyStatRefreshService(SalesDailyStatRepository repository,
                                        DistributedLockTemplate lockTemplate) {
        this.repository = repository;
        this.lockTemplate = lockTemplate;
    }

    public Map<String, Object> refreshForDate(String statDate) {
        LocalDate date = resolveDate(statDate);
        String normalized = date.toString();
        Date startInclusive = Date.from(date.atStartOfDay(STAT_ZONE).toInstant());
        Date endExclusive = Date.from(date.plusDays(1).atStartOfDay(STAT_ZONE).toInstant());

        return lockTemplate.execute("scheduler:sales-daily-stat:" + normalized, 3000L, () -> {
            int salesRows = repository.upsertDailySalesStat(normalized, startInclusive, endExclusive);
            int productRows = repository.upsertDailyProductSalesStat(normalized, startInclusive, endExclusive);
            log.info("销售统计 CQRS 日宽表刷新完成，statDate={}, salesRows={}, productRows={}",
                normalized, salesRows, productRows);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("statDate", normalized);
            result.put("salesRows", salesRows);
            result.put("productRows", productRows);
            return result;
        });
    }

    private LocalDate resolveDate(String raw) {
        if (!StringUtils.hasText(raw)) {
            return LocalDate.now(STAT_ZONE).minusDays(1);
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new BizException("统计日期格式非法，请使用 yyyy-MM-dd");
        }
    }
}
