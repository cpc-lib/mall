package cc.ivera.payment.application.dto;

import lombok.Data;

/**
 * 渠道对账单统一流水记录（屏蔽 Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信 原始协议差异）。
 * 金额单位统一为最小货币单位（分 / 美分），手续费单独记录、绝不混入交易账净额。
 */
@Data
public class ChannelBillRecordDTO {

    /** 渠道编码：STRIPE / APPLE_PAY / GOOGLE_PAY / PAYPAL / ALIPAY / WXPAY */
    private String channelCode;

    /** 记录类型：PAY（支付成功） / REFUND（退款成功） */
    private String recordType;

    /** 渠道交易/退款时间（Asia/Shanghai，格式 yyyy-MM-dd HH:mm:ss） */
    private String tradeTime;

    /** 渠道交易号（Stripe pi_... / PayPal Capture ID / 支付宝 trade_no / 微信 transaction_id） */
    private String channelOrderNo;

    /** 商户业务订单号 */
    private String orderNo;

    /** 渠道退款单号（Stripe re_... / PayPal Refund ID / 微信 refund_id 等） */
    private String channelRefundNo;

    /** 商户退款单号 */
    private String refundNo;

    /** 渠道状态归一化：SUCCESS / REFUND */
    private String tradeStatus;

    /** 支付金额（分，PAY 记录有效） */
    private Integer totalAmount;

    /** 退款金额（分，REFUND 记录有效） */
    private Integer refundAmount;

    /** 渠道手续费（分，仅审计保留，不计入交易账净额） */
    private Integer feeAmount;

    /** 渠道原始报文/行内容（用于差异下钻审计） */
    private String rawLine;
}
