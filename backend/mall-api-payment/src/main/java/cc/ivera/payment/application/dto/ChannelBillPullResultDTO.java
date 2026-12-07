package cc.ivera.payment.application.dto;

import lombok.Data;

import java.util.List;

/**
 * 渠道账单拉取结果：供 mall-bill-service 入库 t_bill_record 并执行双向逐笔对账。
 */
@Data
public class ChannelBillPullResultDTO {

    private String channelCode;

    private String billDate;

    /** 拉取来源描述（如 API_PULL:STRIPE:2026-12-04） */
    private String sourceLabel;

    private List<ChannelBillRecordDTO> records;
}
