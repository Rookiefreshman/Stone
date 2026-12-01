package com.stone.warehouse.domain;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryReconciliationTest {
    @Test
    void calculatesDifferencesWithoutOverflowingLedgerTotals() {
        BigInteger largeTotal = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        InventoryReconciliation result = new InventoryReconciliation("location", "lot", true, true,
                5, 0, largeTotal, BigInteger.ZERO);

        assertThat(result.differenceOnHand()).isEqualTo(BigInteger.valueOf(5).subtract(largeTotal));
        assertThat(result.differenceReserved()).isZero();
        assertThat(result.consistent()).isFalse();
    }

    @Test
    void reportsMissingHistoryEvenWhenBothQuantitiesAreZero() {
        InventoryReconciliation missing = new InventoryReconciliation("location", "lot", true, false,
                0, 0, BigInteger.ZERO, BigInteger.ZERO);
        InventoryReconciliation matched = new InventoryReconciliation("location", "lot", true, true,
                5, 2, BigInteger.valueOf(5), BigInteger.valueOf(2));

        assertThat(missing.differenceOnHand()).isZero();
        assertThat(missing.consistent()).isFalse();
        assertThat(matched.consistent()).isTrue();
    }
}
