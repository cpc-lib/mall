package cc.ivera.order.application.impl;

import cc.ivera.order.application.SalesStatsService;
import cc.ivera.order.application.vo.ChannelRevenueVO;
import cc.ivera.order.application.vo.MonthlySalesVO;
import cc.ivera.order.application.vo.ProductSalesStatVO;
import cc.ivera.order.application.vo.RevenueSummaryVO;
import cc.ivera.order.application.vo.SalesStatsOverviewVO;
import cc.ivera.order.domain.model.ChannelRevenueRecord;
import cc.ivera.order.domain.model.MonthlySalesRecord;
import cc.ivera.order.domain.model.ProductSalesRecord;
import cc.ivera.order.domain.model.SalesSummaryRecord;
import cc.ivera.order.domain.policy.SalesStatsPolicy;
import cc.ivera.order.domain.repository.SalesStatsRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.web.PageVO;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SalesStatsServiceImpl implements SalesStatsService {

    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> ALLOWED_SORT_BY = Set.of(
        "grossRevenue", "netRevenue", "totalOrders", "dealRate", "refundRate", "badOrderRate"
    );

    private final SalesStatsRepository salesStatsRepository;

    public SalesStatsServiceImpl(SalesStatsRepository salesStatsRepository) {
        this.salesStatsRepository = salesStatsRepository;
    }

    @Override
    public SalesStatsOverviewVO getOverview(String startTime, String endTime, Integer months) {
        Date start = parseFilterTime(startTime, false, "开始时间");
        Date end = parseFilterTime(endTime, true, "结束时间");
        if (start != null && end != null && start.after(end)) {
            throw new BizException("开始时间不能晚于结束时间");
        }

        SalesSummaryRecord summaryRec = salesStatsRepository.summarizeOrders(start, end);
        RevenueSummaryVO summary = toSummaryVO(summaryRec);

        int monthWindow = SalesStatsPolicy.normalizeMonths(months, 12);
        YearMonth endYm = end != null
            ? YearMonth.from(end.toInstant().atZone(ZONE_SHANGHAI).toLocalDate())
            : YearMonth.now(ZONE_SHANGHAI);
        List<String> monthKeys = SalesStatsPolicy.buildContinuousMonthKeys(endYm, monthWindow);

        Date trendStart = start != null ? start : toStartOfMonthDate(YearMonth.parse(monthKeys.get(0)));
        Date trendEnd = end != null ? end : toEndOfMonthDate(endYm);
        List<MonthlySalesRecord> monthlyRecords = salesStatsRepository.aggregateMonthlySales(trendStart, trendEnd);
        List<MonthlySalesVO> monthlySales = mergeContinuousMonths(monthKeys, monthlyRecords);

        List<ChannelRevenueRecord> channelRecords = salesStatsRepository.aggregateChannelRevenue(start, end);
        List<ChannelRevenueVO> channelRevenue = toChannelRevenueVOs(channelRecords, summary.getGrossRevenueAmount());

        SalesStatsOverviewVO overview = new SalesStatsOverviewVO();
        overview.setSummary(summary);
        overview.setMonthlySales(monthlySales);
        overview.setChannelRevenue(channelRevenue);
        return overview;
    }

    @Override
    public PageVO<ProductSalesStatVO> listProductStats(String startTime, String endTime,
                                                       String keyword, String sortBy,
                                                       int page, int size) {
        Date start = parseFilterTime(startTime, false, "开始时间");
        Date end = parseFilterTime(endTime, true, "结束时间");
        if (start != null && end != null && start.after(end)) {
            throw new BizException("开始时间不能晚于结束时间");
        }
        String keywordLike = (keyword != null && !keyword.trim().isEmpty())
            ? "%" + keyword.trim() + "%"
            : null;
        String safeSortBy = (sortBy != null && ALLOWED_SORT_BY.contains(sortBy))
            ? sortBy
            : "grossRevenue";
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        long total = salesStatsRepository.countProductSales(start, end, keywordLike);
        if (total == 0L) {
            return buildPage(Collections.emptyList(), 0L, safePage, safeSize);
        }
        long offset = (long) (safePage - 1) * safeSize;
        List<ProductSalesRecord> records = salesStatsRepository.aggregateProductSales(
            start, end, keywordLike, safeSortBy, safeSize, offset
        );
        List<ProductSalesStatVO> list = new ArrayList<>(records.size());
        for (ProductSalesRecord rec : records) {
            list.add(toProductStatVO(rec));
        }
        return buildPage(list, total, safePage, safeSize);
    }

    private <T> PageVO<T> buildPage(List<T> records, long total, int page, int size) {
        PageVO<T> vo = new PageVO<>();
        vo.setRecords(records);
        vo.setTotal(total);
        vo.setPage(page);
        vo.setSize(size);
        return vo;
    }

    private RevenueSummaryVO toSummaryVO(SalesSummaryRecord rec) {
        SalesSummaryRecord r = rec == null ? new SalesSummaryRecord() : rec;
        long badOrders = SalesStatsPolicy.calcBadOrderCount(r.getUnpaidClosedOrderCount(), r.getFullRefundedOrderCount());
        long netRevenue = SalesStatsPolicy.calcNetRevenue(r.getGrossRevenueAmount(), r.getRefundedAmount());

        RevenueSummaryVO vo = new RevenueSummaryVO();
        vo.setTotalOrderCount(r.getTotalOrderCount());
        vo.setPaidOrderCount(r.getPaidOrderCount());
        vo.setUnpaidClosedOrderCount(r.getUnpaidClosedOrderCount());
        vo.setRefundedOrderCount(r.getRefundedOrderCount());
        vo.setFullRefundedOrderCount(r.getFullRefundedOrderCount());
        vo.setBadOrderCount(badOrders);
        vo.setDealRate(SalesStatsPolicy.calcRate(r.getPaidOrderCount(), r.getTotalOrderCount()));
        vo.setRefundRate(SalesStatsPolicy.calcRate(r.getRefundedOrderCount(), r.getPaidOrderCount()));
        vo.setBadOrderRate(SalesStatsPolicy.calcRate(badOrders, r.getTotalOrderCount()));
        vo.setTotalOrderAmount(r.getTotalOrderAmount());
        vo.setGrossRevenueAmount(r.getGrossRevenueAmount());
        vo.setRefundedAmount(r.getRefundedAmount());
        vo.setRefundFrozenAmount(r.getRefundFrozenAmount());
        vo.setNetRevenueAmount(netRevenue);
        vo.setAvgOrderAmount(SalesStatsPolicy.calcAvgOrderAmount(r.getGrossRevenueAmount(), r.getPaidOrderCount()));
        return vo;
    }

    private List<MonthlySalesVO> mergeContinuousMonths(List<String> monthKeys, List<MonthlySalesRecord> records) {
        Map<String, MonthlySalesRecord> byMonth = new HashMap<>();
        if (records != null) {
            for (MonthlySalesRecord rec : records) {
                if (rec != null && rec.getMonth() != null) {
                    byMonth.put(rec.getMonth(), rec);
                }
            }
        }
        List<MonthlySalesVO> result = new ArrayList<>(monthKeys.size());
        for (String month : monthKeys) {
            MonthlySalesRecord r = byMonth.getOrDefault(month, new MonthlySalesRecord());
            long badOrders = SalesStatsPolicy.calcBadOrderCount(r.getUnpaidClosedOrderCount(), r.getFullRefundedOrderCount());
            MonthlySalesVO vo = new MonthlySalesVO();
            vo.setMonth(month);
            vo.setTotalOrderCount(r.getTotalOrderCount());
            vo.setPaidOrderCount(r.getPaidOrderCount());
            vo.setRefundedOrderCount(r.getRefundedOrderCount());
            vo.setBadOrderCount(badOrders);
            vo.setGrossRevenueAmount(r.getGrossRevenueAmount());
            vo.setRefundedAmount(r.getRefundedAmount());
            vo.setNetRevenueAmount(SalesStatsPolicy.calcNetRevenue(r.getGrossRevenueAmount(), r.getRefundedAmount()));
            vo.setDealRate(SalesStatsPolicy.calcRate(r.getPaidOrderCount(), r.getTotalOrderCount()));
            vo.setRefundRate(SalesStatsPolicy.calcRate(r.getRefundedOrderCount(), r.getPaidOrderCount()));
            vo.setBadOrderRate(SalesStatsPolicy.calcRate(badOrders, r.getTotalOrderCount()));
            result.add(vo);
        }
        return result;
    }

    private List<ChannelRevenueVO> toChannelRevenueVOs(List<ChannelRevenueRecord> records, long totalGrossRevenue) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChannelRevenueVO> result = new ArrayList<>(records.size());
        for (ChannelRevenueRecord r : records) {
            ChannelRevenueVO vo = new ChannelRevenueVO();
            vo.setPaymentType(r.getPaymentType() == null || r.getPaymentType().isBlank() ? "未知" : r.getPaymentType());
            vo.setCurrency(r.getCurrency() == null || r.getCurrency().isBlank() ? "CNY" : r.getCurrency());
            vo.setPaidOrderCount(r.getPaidOrderCount());
            vo.setGrossRevenueAmount(r.getGrossRevenueAmount());
            vo.setRefundedAmount(r.getRefundedAmount());
            vo.setNetRevenueAmount(SalesStatsPolicy.calcNetRevenue(r.getGrossRevenueAmount(), r.getRefundedAmount()));
            vo.setRevenueShare(SalesStatsPolicy.calcRate(r.getGrossRevenueAmount(), totalGrossRevenue));
            result.add(vo);
        }
        return result;
    }

    private ProductSalesStatVO toProductStatVO(ProductSalesRecord r) {
        long badOrders = SalesStatsPolicy.calcBadOrderCount(r.getUnpaidClosedOrderCount(), r.getFullRefundedOrderCount());
        ProductSalesStatVO vo = new ProductSalesStatVO();
        vo.setProductId(r.getProductId());
        vo.setSpuId(r.getSpuId());
        vo.setProductTitle(r.getProductTitle());
        vo.setSkuSpecText(r.getSkuSpecText());
        vo.setTotalOrderCount(r.getTotalOrderCount());
        vo.setPaidOrderCount(r.getPaidOrderCount());
        vo.setUnpaidClosedOrderCount(r.getUnpaidClosedOrderCount());
        vo.setRefundedOrderCount(r.getRefundedOrderCount());
        vo.setFullRefundedOrderCount(r.getFullRefundedOrderCount());
        vo.setBadOrderCount(badOrders);
        vo.setOrderedQty(r.getOrderedQty());
        vo.setPaidQty(r.getPaidQty());
        vo.setRefundedQty(r.getRefundedQty());
        vo.setGrossRevenueAmount(r.getGrossRevenueAmount());
        vo.setRefundedAmount(r.getRefundedAmount());
        vo.setNetRevenueAmount(SalesStatsPolicy.calcNetRevenue(r.getGrossRevenueAmount(), r.getRefundedAmount()));
        vo.setDealRate(SalesStatsPolicy.calcRate(r.getPaidOrderCount(), r.getTotalOrderCount()));
        vo.setRefundRate(SalesStatsPolicy.calcRate(r.getRefundedOrderCount(), r.getPaidOrderCount()));
        vo.setBadOrderRate(SalesStatsPolicy.calcRate(badOrders, r.getTotalOrderCount()));
        return vo;
    }

    private Date parseFilterTime(String raw, boolean endOfDay, String label) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String text = raw.trim();
        try {
            LocalDateTime ldt;
            if (text.length() == 10) {
                LocalDate d = LocalDate.parse(text, DATE_FMT);
                ldt = endOfDay ? d.atTime(LocalTime.of(23, 59, 59, 999_000_000)) : d.atStartOfDay();
            } else {
                ldt = LocalDateTime.parse(text, DATE_TIME_FMT);
            }
            return Date.from(ldt.atZone(ZONE_SHANGHAI).toInstant());
        } catch (DateTimeParseException e) {
            throw new BizException(label + "格式错误，请使用 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
        }
    }

    private Date toStartOfMonthDate(YearMonth ym) {
        return Date.from(ym.atDay(1).atStartOfDay(ZONE_SHANGHAI).toInstant());
    }

    private Date toEndOfMonthDate(YearMonth ym) {
        return Date.from(ym.atEndOfMonth().atTime(LocalTime.of(23, 59, 59, 999_000_000))
            .atZone(ZONE_SHANGHAI).toInstant());
    }
}
