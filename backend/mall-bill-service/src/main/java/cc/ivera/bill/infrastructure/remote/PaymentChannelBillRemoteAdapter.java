package cc.ivera.bill.infrastructure.remote;

import cc.ivera.api.payment.PaymentChannelBillApi;
import cc.ivera.bill.infrastructure.remote.client.PaymentLedgerFeignClient;
import cc.ivera.payment.application.dto.ChannelBillPullResultDTO;
import cc.ivera.payment.application.dto.InternalChannelBillPullRequest;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.web.R;
import org.springframework.stereotype.Component;

/**
 * 多渠道对账单拉取远程适配器：通过 payment-service 内部接口拉取各支付渠道流水。
 */
@Component
public class PaymentChannelBillRemoteAdapter implements PaymentChannelBillApi {

    private final PaymentLedgerFeignClient client;

    public PaymentChannelBillRemoteAdapter(PaymentLedgerFeignClient client) {
        this.client = client;
    }

    @Override
    public ChannelBillPullResultDTO pullChannelBill(String channelCode, String billDate) {
        R<ChannelBillPullResultDTO> resp = client.pullChannelBill(new InternalChannelBillPullRequest(channelCode, billDate));
        if (resp == null) {
            throw new BizException("支付服务响应为空，无法拉取渠道对账单");
        }
        if (resp.getCode() == null || resp.getCode() != 0) {
            throw new BizException(resp.getMessage() == null ? "拉取渠道对账单失败" : resp.getMessage());
        }
        return resp.getData();
    }
}
