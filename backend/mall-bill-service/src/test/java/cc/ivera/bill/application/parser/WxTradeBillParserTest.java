package cc.ivera.bill.application.parser;

import cc.ivera.bill.domain.model.BillRecord;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WxTradeBillParserTest {

    @Test
    void parsedWechatRecordCarriesCnyCurrencySnapshot() {
        String csv = "交易时间,微信订单号,商户订单号,交易类型,交易状态,订单金额\n"
            + "`2026-11-25 10:00:00,`WX-1,`ORD-1,`JSAPI,`SUCCESS,`1.00";

        ParsedBill parsed = new WxTradeBillParser().parse(csv, "WXPAY", "2026-11-25");

        assertEquals(1, parsed.getPayRecords().size());
        BillRecord record = parsed.getPayRecords().get(0);
        assertEquals("CNY", record.getCurrency());
        assertEquals(0, java.math.BigDecimal.ONE.compareTo(record.getExchangeRate()));
    }
}
