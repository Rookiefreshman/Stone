package com.stone.warehouse.domain;

import java.util.List;

public interface ReconciliationSnapshotRepository {
    ReconciliationSnapshot find(String warehouseId, String id);
    ReconciliationSnapshot findByKey(String warehouseId, String requestKey);
    List<ReconciliationSnapshot> list(String warehouseId, int limit, int offset);
    void insert(String id, String warehouseId, String requestKey);
    void capture(String id, String warehouseId);
    List<ReconciliationSnapshotLine> lines(String warehouseId, String id, int limit, int offset,
                                           boolean differencesOnly);
    List<ReconciliationSnapshotLine> linesAfter(String warehouseId, String id, String afterLocationId,
                                               String afterLotId, int limit, boolean differencesOnly);
}
