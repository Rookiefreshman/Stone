package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.ReconciliationSnapshot;
import com.stone.warehouse.domain.ReconciliationSnapshotLine;
import com.stone.warehouse.infrastructure.SnapshotRows.LineRow;
import com.stone.warehouse.infrastructure.SnapshotRows.SnapshotRow;

final class SnapshotConverter {
    private SnapshotConverter() {}

    static ReconciliationSnapshot toDomain(SnapshotRow row) {
        return new ReconciliationSnapshot(row.id, row.warehouseId, row.requestKey, row.createdAt,
                row.rowCount, row.differenceCount);
    }

    static ReconciliationSnapshotLine toDomain(LineRow row) {
        return new ReconciliationSnapshotLine(InventoryConverter.toDomain(row),
                row.locationCode, row.skuCode, row.batchCode);
    }
}
