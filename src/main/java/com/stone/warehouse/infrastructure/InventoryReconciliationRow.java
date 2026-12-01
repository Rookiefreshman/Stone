package com.stone.warehouse.infrastructure;

import java.math.BigDecimal;

class InventoryReconciliationRow {
    String locationId;
    String lotId;
    boolean balancePresent;
    boolean ledgerPresent;
    long onHand;
    long reserved;
    BigDecimal ledgerOnHand;
    BigDecimal ledgerReserved;
}
