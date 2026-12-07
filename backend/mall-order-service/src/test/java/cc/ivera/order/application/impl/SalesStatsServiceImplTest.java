package cc.ivera.order.application.impl;

import cc.ivera.order.application.vo.ProductSalesStatVO;
import cc.ivera.order.application.vo.SalesStatsOverviewVO;
import cc.ivera.order.domain.model.ChannelRevenueRecord;
import cc.ivera.order.domain.model.MonthlySalesRecord;
import cc.ivera.order.domain.model.ProductSalesRecord;
import cc.ivera.order.domain.model.SalesSummaryRecord;
import cc.ivera.order.domain.repository.SalesStatsRepository;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.web.PageVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesStatsServiceImplTest {

    @Mock
    private SalesStatsRepository salesStatsRepository;

    private SalesStatsServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SalesStatsServiceImpl(salesStatsRepository);
    }

    @Test
    void getOverviewComputesSummaryContinuousMonthsAndChannelShares() {
        SalesSummaryRecord summary = new SalesSummaryRecord();
        summary.setTotalOrderCount(10);
        summary.setPaidOrderCount(8);
        summary.setUnpaidClosedOrderCount(2);
        summary.setRefundedOrderCount(2);
        summary.setFullRefundedOrderCount(1);
        summary.setTotalOrderAmount(100000);
        summary.setGrossRevenueAmount(80000);
        summary.setRefundedAmount(15000);
        summary.setRefundFrozenAmount(5000);

        MonthlySalesRecord feb = new MonthlySalesRecord();
        feb.setMonth("2026-02");
        feb.setTotalOrderCount(4);
        feb.setPaidOrderCount(3);
        feb.setUnpaidClosedOrderCount(1);
        feb.setRefundedOrderCount(1);
        feb.setFullRefundedOrderCount(0);
        feb.setGrossRevenueAmount(30000);
        feb.setRefundedAmount(5000);

        ChannelRevenueRecord wx = new ChannelRevenueRecord();
        wx.setPaymentType("微信");
        wx.setPaidOrderCount(6);
        wx.setGrossRevenueAmount(60000);
        wx.setRefundedAmount(10000);

        ChannelRevenueRecord ali = new ChannelRevenueRecord();
        ali.setPaymentType("支付宝");
        ali.setPaidOrderCount(2);
        ali.setGrossRevenueAmount(20000);
        ali.setRefundedAmount(5000);

        when(salesStatsRepository.summarizeOrders(any(), any())).thenReturn(summary);
        when(salesStatsRepository.aggregateMonthlySales(any(), any())).thenReturn(List.of(feb));
        when(salesStatsRepository.aggregateChannelRevenue(any(), any())).thenReturn(List.of(wx, ali));

        SalesStatsOverviewVO overview = service.getOverview("2026-01-01", "2026-03-31", 3);

        assertEquals(new BigDecimal("80.00"), overview.getSummary().getDealRate());
        assertEquals(new BigDecimal("25.00"), overview.getSummary().getRefundRate());
        assertEquals(3L, overview.getSummary().getBadOrderCount());
        assertEquals(new BigDecimal("30.00"), overview.getSummary().getBadOrderRate());
        assertEquals(65000L, overview.getSummary().getNetRevenueAmount());
        assertEquals(10000L, overview.getSummary().getAvgOrderAmount());

        // 连续 3 个月（2026-01 / 2026-02 / 2026-03），无数据月份自动补 0
        assertEquals(3, overview.getMonthlySales().size());
        assertEquals("2026-01", overview.getMonthlySales().get(0).getMonth());
        assertEquals(0L, overview.getMonthlySales().get(0).getGrossRevenueAmount());
        assertEquals("2026-02", overview.getMonthlySales().get(1).getMonth());
        assertEquals(25000L, overview.getMonthlySales().get(1).getNetRevenueAmount());
        assertEquals("2026-03", overview.getMonthlySales().get(2).getMonth());

        assertEquals(2, overview.getChannelRevenue().size());
        assertEquals(new BigDecimal("75.00"), overview.getChannelRevenue().get(0).getRevenueShare());
        assertEquals(new BigDecimal("25.00"), overview.getChannelRevenue().get(1).getRevenueShare());
    }

    @Test
    void getOverviewRejectsInvalidDateRange() {
        assertThrows(BizException.class, () -> service.getOverview("2026-05-01", "2026-04-01", 6));
        assertThrows(BizException.class, () -> service.getOverview("bad-date", null, 6));
    }

    @Test
    void listProductStatsComputesRatesAndSanitizesSortBy() {
        ProductSalesRecord rec = new ProductSalesRecord();
        rec.setProductId(101L);
        rec.setSpuId(10L);
        rec.setProductTitle("无线耳机");
        rec.setSkuSpecText("白色 / 标准版");
        rec.setTotalOrderCount(20);
        rec.setPaidOrderCount(16);
        rec.setUnpaidClosedOrderCount(3);
        rec.setRefundedOrderCount(4);
        rec.setFullRefundedOrderCount(2);
        rec.setOrderedQty(25);
        rec.setPaidQty(20);
        rec.setRefundedQty(5);
        rec.setGrossRevenueAmount(160000);
        rec.setRefundedAmount(40000);

        when(salesStatsRepository.countProductSales(isNull(), isNull(), eq("%耳机%"))).thenReturn(1L);
        when(salesStatsRepository.aggregateProductSales(isNull(), isNull(), eq("%耳机%"), eq("grossRevenue"), eq(20), eq(0L)))
            .thenReturn(List.of(rec));

        PageVO<ProductSalesStatVO> page = service.listProductStats(null, null, " 耳机 ", "invalidSort", 1, 20);

        verify(salesStatsRepository).aggregateProductSales(isNull(), isNull(), eq("%耳机%"), eq("grossRevenue"), eq(20), eq(0L));
        assertEquals(1L, page.getTotal());
        ProductSalesStatVO vo = page.getRecords().get(0);
        assertEquals(new BigDecimal("80.00"), vo.getDealRate());
        assertEquals(new BigDecimal("25.00"), vo.getRefundRate());
        assertEquals(5L, vo.getBadOrderCount());
        assertEquals(new BigDecimal("25.00"), vo.getBadOrderRate());
        assertEquals(120000L, vo.getNetRevenueAmount());
    }
}
