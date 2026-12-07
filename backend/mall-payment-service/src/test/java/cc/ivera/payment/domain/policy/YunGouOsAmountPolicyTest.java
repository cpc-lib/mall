package cc.ivera.payment.domain.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class YunGouOsAmountPolicyTest {

    @Test
    void fenToYuanShouldFormatExactlyTwoDecimals() {
        assertEquals("0.01", YunGouOsAmountPolicy.fenToYuan(1));
        assertEquals("1.00", YunGouOsAmountPolicy.fenToYuan(100));
        assertEquals("123.45", YunGouOsAmountPolicy.fenToYuan(12345));
    }

    @Test
    void fenToYuanShouldRejectNonPositive() {
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.fenToYuan(null));
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.fenToYuan(0));
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.fenToYuan(-10));
    }

    @Test
    void yuanToFenShouldConvertExactlyAndRejectInvalidInput() {
        assertEquals(1, YunGouOsAmountPolicy.yuanToFen("0.01"));
        assertEquals(100, YunGouOsAmountPolicy.yuanToFen("1"));
        assertEquals(12345, YunGouOsAmountPolicy.yuanToFen("123.45"));

        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.yuanToFen("0.001"));
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.yuanToFen("0"));
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.yuanToFen("-1.00"));
        assertThrows(IllegalArgumentException.class, () -> YunGouOsAmountPolicy.yuanToFen("abc"));
    }
}
