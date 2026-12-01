package com.stone.warehouse.domain;

import java.math.BigInteger;

public final class InventoryReconciliation {
    public final String locationId;
    public final String lotId;
    public final boolean balancePresent;
    public final boolean ledgerPresent;
    public final long onHand;
    public final long reserved;
    public final BigInteger ledgerOnHand;
    public final BigInteger ledgerReserved;

    public InventoryReconciliation(String locationId, String lotId, boolean balancePresent, boolean ledgerPresent,
                                   long onHand, long reserved, BigInteger ledgerOnHand, BigInteger ledgerReserved) {
        this.locationId = locationId;
        this.lotId = lotId;
        this.balancePresent = balancePresent;
        this.ledgerPresent = ledgerPresent;
        this.onHand = onHand;
        this.reserved = reserved;
        this.ledgerOnHand = ledgerOnHand;
        this.ledgerReserved = ledgerReserved;
    }

    public BigInteger differenceOnHand() {
        return BigInteger.valueOf(onHand).subtract(ledgerOnHand);
    }

    public BigInteger differenceReserved() {
        return BigInteger.valueOf(reserved).subtract(ledgerReserved);
    }

    public boolean consistent() {
        return balancePresent && ledgerPresent && differenceOnHand().signum() == 0
                && differenceReserved().signum() == 0;
    }
}
