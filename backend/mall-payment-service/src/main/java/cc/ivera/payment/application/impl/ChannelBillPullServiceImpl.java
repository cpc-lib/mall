package cc.ivera.payment.application.impl;

import cc.ivera.api.payment.PaymentChannelBillApi;
import cc.ivera.payment.application.AliPayService;
import cc.ivera.payment.application.dto.ChannelBillPullResultDTO;
import cc.ivera.payment.application.dto.ChannelBillRecordDTO;
import cc.ivera.payment.application.wxpay.WxPayBillFacade;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway;
import cc.ivera.payment.domain.gateway.PayPalChannelGateway.PayPalTransactionItem;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripePaymentLedgerItem;
import cc.ivera.payment.domain.gateway.StripeChannelGateway.StripeRefundLedgerItem;
import cc.ivera.payment.domain.model.PaymentAppConfig;
import cc.ivera.payment.domain.policy.PayPalAmountPolicy;
import cc.ivera.shared.domain.exception.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 多渠道交易对账单拉取服务实现：统一从 Stripe / Apple Pay / Google Pay / PayPal / 支付宝 / 微信
 * 拉取指定自然日（Asia/Shanghai [00:00, 次日00:00)）的渠道支付与退款流水，归一化为 ChannelBillRecordDTO。
 */
@Service
@Slf4j
public class ChannelBillPullServiceImpl implements PaymentChannelBillApi {

    private static final ZoneId BILL_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TRADE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter ISO_OFFSET_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

    private final PaymentConfigGateway paymentConfigGateway;
    private final StripeChannelGateway stripeChannelGateway;
    private final PayPalChannelGateway payPalChannelGateway;
    private final AliPayService aliPayService;
    private final WxPayBillFacade wxPayBillFacade;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public ChannelBillPullServiceImpl(PaymentConfigGateway paymentConfigGateway,
                                      StripeChannelGateway stripeChannelGateway,
                                      PayPalChannelGateway payPalChannelGateway,
                                      AliPayService aliPayService,
                                      WxPayBillFacade wxPayBillFacade) {
        this.paymentConfigGateway = paymentConfigGateway;
        this.stripeChannelGateway = stripeChannelGateway;
        this.payPalChannelGateway = payPalChannelGateway;
        this.aliPayService = aliPayService;
        this.wxPayBillFacade = wxPayBillFacade;
    }

    @Override
    public ChannelBillPullResultDTO pullChannelBill(String channelCode, String billDate) {
        if (!StringUtils.hasText(channelCode) || !StringUtils.hasText(billDate)) {
            throw new BizException("渠道编码与账单日期不能为空");
        }
        String code = channelCode.trim().toUpperCase(Locale.ROOT);
        LocalDate date;
        try {
            date = LocalDate.parse(billDate.trim());
        } catch (Exception e) {
            throw new BizException("账单日期格式错误，请使用 yyyy-MM-dd");
        }
        ZonedDateTime dayStart = date.atStartOfDay(BILL_ZONE);
        ZonedDateTime dayEnd = date.plusDays(1).atStartOfDay(BILL_ZONE);

        List<ChannelBillRecordDTO> records = switch (code) {
            case PaymentConfigGateway.CHANNEL_STRIPE,
                 PaymentConfigGateway.CHANNEL_APPLE_PAY,
                 PaymentConfigGateway.CHANNEL_GOOGLE_PAY -> pullStripeFamily(code, dayStart, dayEnd);
            case PaymentConfigGateway.CHANNEL_PAYPAL -> pullPayPal(dayStart, dayEnd);
            case PaymentConfigGateway.CHANNEL_ALIPAY -> pullAlipay(date.toString());
            case PaymentConfigGateway.CHANNEL_WXPAY -> pullWxPay(date.toString());
            default -> throw new BizException("暂不支持从该渠道拉取对账单：" + code);
        };

        ChannelBillPullResultDTO result = new ChannelBillPullResultDTO();
        result.setChannelCode(code);
        result.setBillDate(date.toString());
        result.setSourceLabel("API_PULL:" + code + ":" + date);
        result.setRecords(records);
        return result;
    }

    private List<ChannelBillRecordDTO> pullStripeFamily(String channelCode, ZonedDateTime dayStart, ZonedDateTime dayEnd) {
        PaymentAppConfig cfg = resolveStripeConfig(channelCode);
        long startSec = dayStart.toEpochSecond();
        long endSec = dayEnd.toEpochSecond();

        List<StripePaymentLedgerItem> payments = stripeChannelGateway.listPaymentIntentsByTimeRange(cfg, startSec, endSec);
        List<StripeRefundLedgerItem> refunds = stripeChannelGateway.listRefundsByTimeRange(cfg, startSec, endSec);

        List<ChannelBillRecordDTO> records = new ArrayList<>();
        if (payments != null) {
            for (StripePaymentLedgerItem pi : payments) {
                if (!"succeeded".equalsIgnoreCase(pi.status())) {
                    continue;
                }
                if (!matchesStripeWalletChannel(channelCode, pi.walletType())) {
                    continue;
                }
                ChannelBillRecordDTO dto = new ChannelBillRecordDTO();
                dto.setChannelCode(channelCode);
                dto.setRecordType("PAY");
                dto.setTradeTime(formatEpoch(pi.createdEpochSec()));
                dto.setChannelOrderNo(pi.paymentIntentId());
                dto.setOrderNo(StringUtils.hasText(pi.orderNo()) ? pi.orderNo() : pi.paymentNo());
                dto.setTradeStatus("SUCCESS");
                dto.setTotalAmount(pi.amountReceived() == null ? 0 : pi.amountReceived().intValue());
                dto.setRefundAmount(0);
                dto.setFeeAmount(0);
                dto.setRawLine(pi.rawBody());
                records.add(dto);
            }
        }
        if (refunds != null) {
            for (StripeRefundLedgerItem rf : refunds) {
                if (!"succeeded".equalsIgnoreCase(rf.status())) {
                    continue;
                }
                if (!matchesStripeWalletChannel(channelCode, rf.walletType())) {
                    continue;
                }
                ChannelBillRecordDTO dto = new ChannelBillRecordDTO();
                dto.setChannelCode(channelCode);
                dto.setRecordType("REFUND");
                dto.setTradeTime(formatEpoch(rf.createdEpochSec()));
                dto.setChannelOrderNo(rf.paymentIntentId());
                dto.setChannelRefundNo(rf.refundId());
                dto.setRefundNo(StringUtils.hasText(rf.refundNo()) ? rf.refundNo() : rf.refundId());
                dto.setTradeStatus("REFUND");
                dto.setTotalAmount(0);
                dto.setRefundAmount(rf.amount() == null ? 0 : rf.amount().intValue());
                dto.setFeeAmount(0);
                dto.setRawLine(rf.rawBody());
                records.add(dto);
            }
        }
        return records;
    }

    private boolean matchesStripeWalletChannel(String channelCode, String walletType) {
        if (PaymentConfigGateway.CHANNEL_APPLE_PAY.equals(channelCode)) {
            return "apple_pay".equalsIgnoreCase(walletType);
        }
        if (PaymentConfigGateway.CHANNEL_GOOGLE_PAY.equals(channelCode)) {
            return "google_pay".equalsIgnoreCase(walletType);
        }
        return true;
    }

    private PaymentAppConfig resolveStripeConfig(String channelCode) {
        PaymentAppConfig cfg = paymentConfigGateway.getDefaultAppConfigByChannelCode(channelCode);
        if (cfg != null && StringUtils.hasText(cfg.getStripeSecretKey())) {
            return cfg;
        }
        PaymentAppConfig master = paymentConfigGateway.getDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_STRIPE);
        if (master != null && StringUtils.hasText(master.getStripeSecretKey())) {
            return master;
        }
        throw new BizException(channelCode + " 渠道未配置 Stripe Secret Key，无法拉取对账单");
    }

    private List<ChannelBillRecordDTO> pullPayPal(ZonedDateTime dayStart, ZonedDateTime dayEnd) {
        PaymentAppConfig cfg = paymentConfigGateway.getRequiredDefaultAppConfigByChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
        List<PayPalTransactionItem> txList = payPalChannelGateway.listTransactionsByTimeRange(
            cfg, dayStart.format(ISO_OFFSET_FMT), dayEnd.format(ISO_OFFSET_FMT));

        List<ChannelBillRecordDTO> records = new ArrayList<>();
        if (txList == null) {
            return records;
        }
        for (PayPalTransactionItem tx : txList) {
            if (!"S".equalsIgnoreCase(tx.status())) {
                continue;
            }
            if (!StringUtils.hasText(tx.amountValue())) {
                continue;
            }
            BigDecimal val = new BigDecimal(tx.amountValue().trim());
            boolean isRefund = val.signum() < 0 || "T1107".equalsIgnoreCase(tx.eventCode());
            int absFen = val.abs().multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue();
            int feeFen = StringUtils.hasText(tx.feeValue())
                ? new BigDecimal(tx.feeValue().trim()).abs().multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).intValue()
                : 0;

            ChannelBillRecordDTO dto = new ChannelBillRecordDTO();
            dto.setChannelCode(PaymentConfigGateway.CHANNEL_PAYPAL);
            dto.setTradeTime(normalizeIsoToBillZone(tx.updatedDate()));
            dto.setFeeAmount(feeFen);
            dto.setRawLine(tx.rawBody());
            if (isRefund) {
                dto.setRecordType("REFUND");
                dto.setTradeStatus("REFUND");
                dto.setChannelOrderNo(tx.referenceId());
                dto.setChannelRefundNo(tx.transactionId());
                dto.setRefundNo(StringUtils.hasText(tx.invoiceId()) ? tx.invoiceId() : tx.transactionId());
                dto.setOrderNo(tx.customField());
                dto.setTotalAmount(0);
                dto.setRefundAmount(absFen);
            } else {
                dto.setRecordType("PAY");
                dto.setTradeStatus("SUCCESS");
                dto.setChannelOrderNo(tx.transactionId());
                dto.setOrderNo(StringUtils.hasText(tx.customField()) ? tx.customField() : tx.invoiceId());
                dto.setTotalAmount(absFen);
                dto.setRefundAmount(0);
            }
            records.add(dto);
        }
        return records;
    }

    private List<ChannelBillRecordDTO> pullAlipay(String billDate) {
        String downloadUrl = aliPayService.queryBill(billDate, "trade");
        if (!StringUtils.hasText(downloadUrl)) {
            throw new BizException("支付宝未返回对账单下载地址（可能该日无交易或渠道未配置）");
        }
        try {
            HttpResponse<byte[]> resp = httpClient.send(
                HttpRequest.newBuilder().uri(URI.create(downloadUrl)).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new BizException("下载支付宝对账单失败，HTTP " + resp.statusCode());
            }
            return parseAlipayZipOrCsv(resp.body());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("拉取解析支付宝对账单失败：" + e.getMessage());
        }
    }

    private List<ChannelBillRecordDTO> parseAlipayZipOrCsv(byte[] bytes) throws Exception {
        List<ChannelBillRecordDTO> records = new ArrayList<>();
        Charset gbk = Charset.forName("GBK");
        if (bytes.length >= 2 && bytes[0] == 'P' && bytes[1] == 'K') {
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes), gbk)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && entry.getName().endsWith(".csv") && !entry.getName().contains("汇总")) {
                        parseAlipayCsvReader(new BufferedReader(new InputStreamReader(zis, gbk)), records);
                    }
                }
            }
        } else {
            parseAlipayCsvReader(new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes), gbk)), records);
        }
        return records;
    }

    private void parseAlipayCsvReader(BufferedReader reader, List<ChannelBillRecordDTO> out) throws Exception {
        String line;
        boolean headerSeen = false;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (!headerSeen) {
                if (trimmed.contains("支付宝交易号") && trimmed.contains("商户订单号")) {
                    headerSeen = true;
                }
                continue;
            }
            String[] cols = trimmed.split(",", -1);
            if (cols.length < 13) {
                continue;
            }
            String channelTradeNo = cleanCell(cols[0]);
            String outTradeNo = cleanCell(cols[1]);
            String bizType = cleanCell(cols[2]);
            String finishTime = cleanCell(cols[5]);
            String orderAmountYuan = cleanCell(cols[11]);
            String refundBatchNo = cols.length > 21 ? cleanCell(cols[21]) : "";
            String serviceFeeYuan = cols.length > 22 ? cleanCell(cols[22]) : "";

            int amountFen = yuanToAbsFen(orderAmountYuan);
            int feeFen = yuanToAbsFen(serviceFeeYuan);
            boolean isRefund = bizType.contains("退款");

            ChannelBillRecordDTO dto = new ChannelBillRecordDTO();
            dto.setChannelCode(PaymentConfigGateway.CHANNEL_ALIPAY);
            dto.setTradeTime(finishTime);
            dto.setChannelOrderNo(channelTradeNo);
            dto.setOrderNo(outTradeNo);
            dto.setFeeAmount(feeFen);
            dto.setRawLine(trimmed);
            if (isRefund) {
                dto.setRecordType("REFUND");
                dto.setTradeStatus("REFUND");
                dto.setRefundNo(StringUtils.hasText(refundBatchNo) ? refundBatchNo : channelTradeNo);
                dto.setChannelRefundNo(refundBatchNo);
                dto.setTotalAmount(0);
                dto.setRefundAmount(amountFen);
            } else {
                dto.setRecordType("PAY");
                dto.setTradeStatus("SUCCESS");
                dto.setTotalAmount(amountFen);
                dto.setRefundAmount(0);
            }
            out.add(dto);
        }
    }

    private List<ChannelBillRecordDTO> pullWxPay(String billDate) {
        String csv = wxPayBillFacade.downloadBill(billDate, "tradebill", "ALL", null, null);
        if (!StringUtils.hasText(csv)) {
            throw new BizException("微信支付未返回交易账单内容");
        }
        List<ChannelBillRecordDTO> records = new ArrayList<>();
        String[] lines = csv.split("\\r?\\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || !line.startsWith("`")) {
                continue;
            }
            String[] cols = line.split(",", -1);
            if (cols.length < 23) {
                continue;
            }
            String tradeTime = cleanCell(cols[0]);
            String wxOrderNo = cleanCell(cols[5]);
            String outTradeNo = cleanCell(cols[6]);
            String tradeStatus = cleanCell(cols[9]);
            int totalFen = yuanToAbsFen(cleanCell(cols[12]));
            String wxRefundNo = cleanCell(cols[14]);
            String outRefundNo = cleanCell(cols[15]);
            int refundFen = yuanToAbsFen(cleanCell(cols[16]));
            int feeFen = yuanToAbsFen(cleanCell(cols[22]));

            boolean isRefund = "REFUND".equalsIgnoreCase(tradeStatus);
            ChannelBillRecordDTO dto = new ChannelBillRecordDTO();
            dto.setChannelCode(PaymentConfigGateway.CHANNEL_WXPAY);
            dto.setTradeTime(tradeTime);
            dto.setChannelOrderNo(wxOrderNo);
            dto.setOrderNo(outTradeNo);
            dto.setFeeAmount(feeFen);
            dto.setRawLine(line);
            if (isRefund) {
                dto.setRecordType("REFUND");
                dto.setTradeStatus("REFUND");
                dto.setChannelRefundNo(wxRefundNo);
                dto.setRefundNo(outRefundNo);
                dto.setTotalAmount(0);
                dto.setRefundAmount(refundFen);
            } else {
                dto.setRecordType("PAY");
                dto.setTradeStatus("SUCCESS");
                dto.setTotalAmount(totalFen);
                dto.setRefundAmount(0);
            }
            records.add(dto);
        }
        return records;
    }

    private String cleanCell(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        return t.startsWith("`") ? t.substring(1).trim() : t;
    }

    private int yuanToAbsFen(String raw) {
        if (!StringUtils.hasText(raw)) return 0;
        try {
            return new BigDecimal(raw.trim()).abs().multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP).intValue();
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String formatEpoch(Long epochSec) {
        if (epochSec == null || epochSec <= 0L) return "";
        return Instant.ofEpochSecond(epochSec).atZone(BILL_ZONE).format(TRADE_TIME_FMT);
    }

    private String normalizeIsoToBillZone(String iso) {
        if (!StringUtils.hasText(iso)) return "";
        try {
            return ZonedDateTime.parse(iso.trim()).withZoneSameInstant(BILL_ZONE).format(TRADE_TIME_FMT);
        } catch (Exception e) {
            return iso.trim();
        }
    }
}
