package com.stone.warehouse.domain;

public final class ReconciliationSnapshotLine {
    public final InventoryReconciliation reconciliation;
    public final String locationCode;
    public final String skuCode;
    public final String batchCode;

    public ReconciliationSnapshotLine(InventoryReconciliation reconciliation, String locationCode,
                                      String skuCode, String batchCode) {
        this.reconciliation = reconciliation;
        this.locationCode = locationCode;
        this.skuCode = skuCode;
        this.batchCode = batchCode;
    }
}
