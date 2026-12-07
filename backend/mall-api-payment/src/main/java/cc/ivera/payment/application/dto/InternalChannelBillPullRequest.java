package cc.ivera.payment.application.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class InternalChannelBillPullRequest {

    private String channelCode;

    private String billDate;
}
