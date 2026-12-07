package cc.ivera.bill.application.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class PullChannelBillRequest {

    @NotBlank(message = "支付渠道编码不能为空")
    private String channelCode;

    @NotBlank(message = "对账日期不能为空（yyyy-MM-dd）")
    private String billDate;
}
