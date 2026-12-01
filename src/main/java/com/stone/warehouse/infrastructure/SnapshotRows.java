package com.stone.warehouse.infrastructure;

import java.time.LocalDateTime;

final class SnapshotRows {
    private SnapshotRows() {}

    static class SnapshotRow {
        String id;
        String warehouseId;
        String requestKey;
        LocalDateTime createdAt;
        long rowCount;
        long differenceCount;
    }

    static class LineRow extends InventoryReconciliationRow {
        String locationCode;
        String skuCode;
        String batchCode;
    }
}
