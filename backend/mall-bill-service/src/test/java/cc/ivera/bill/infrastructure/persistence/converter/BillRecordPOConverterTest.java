package cc.ivera.bill.infrastructure.persistence.converter;

import cc.ivera.bill.domain.model.BillRecord;
import cc.ivera.bill.infrastructure.persistence.po.BillRecordPO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BillRecordPOConverterTest {

    @Test
    void currencyAndExchangeRateRoundTrip() {
        BillRecord domain = new BillRecord();
        domain.setId(1L);
        domain.setCurrency("CNY");
        domain.setExchangeRate(new BigDecimal("1.000000"));

        BillRecordPO po = BillRecordPOConverter.toPO(domain);
        assertEquals("CNY", po.getCurrency());
        assertEquals(new BigDecimal("1.000000"), po.getExchangeRate());

        BillRecord restored = BillRecordPOConverter.toDomain(po);
        assertEquals("CNY", restored.getCurrency());
        assertEquals(new BigDecimal("1.000000"), restored.getExchangeRate());
    }
}
