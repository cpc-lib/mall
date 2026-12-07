package cc.ivera.order.application.vo;

import lombok.Data;

import java.util.List;

/**
 * 管理员销售统计总览响应 VO：核心收入汇总 + 月度销售趋势 + 渠道收入构成。
 */
@Data
public class SalesStatsOverviewVO {
    private RevenueSummaryVO summary;
    private List<MonthlySalesVO> monthlySales;
    private List<ChannelRevenueVO> channelRevenue;
}
