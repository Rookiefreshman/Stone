package com.stone.warehouse.application;

import com.stone.warehouse.domain.ReconciliationSnapshot;
import com.stone.warehouse.domain.ReconciliationSnapshotLine;
import com.stone.warehouse.domain.ReconciliationSnapshotRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static com.stone.warehouse.domain.WarehouseProblem.found;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ReconciliationSnapshotService {
    private final WarehouseRepository warehouses;
    private final ReconciliationSnapshotRepository snapshots;

    public ReconciliationSnapshotService(WarehouseRepository warehouses, ReconciliationSnapshotRepository snapshots) {
        this.warehouses = warehouses;
        this.snapshots = snapshots;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReconciliationSnapshot create(String warehouseId, String requestKey) {
        String key = ReconciliationSnapshot.normalizeRequestKey(requestKey);
        found(warehouses.lockWarehouse(warehouseId), "仓库");
        ReconciliationSnapshot existing = snapshots.findByKey(warehouseId, key);
        if (existing != null) {
            return existing;
        }
        String id = UUID.randomUUID().toString();
        snapshots.insert(id, warehouseId, key);
        snapshots.capture(id, warehouseId);
        return found(snapshots.find(warehouseId, id), "对账快照");
    }

    public ReconciliationSnapshot get(String warehouseId, String id) {
        return found(snapshots.find(warehouseId, id), "对账快照");
    }

    public List<ReconciliationSnapshot> list(String warehouseId, int limit, int offset) {
        return snapshots.list(warehouseId, limit, offset);
    }

    public List<ReconciliationSnapshotLine> lines(String warehouseId, String id, int limit, int offset,
                                                  boolean differencesOnly) {
        get(warehouseId, id);
        return snapshots.lines(warehouseId, id, limit, offset, differencesOnly);
    }

    public List<ReconciliationSnapshotLine> linesAfter(String warehouseId, String id,
                                                      String afterLocationId, String afterLotId, int limit,
                                                      boolean differencesOnly) {
        return snapshots.linesAfter(warehouseId, id, afterLocationId, afterLotId, limit, differencesOnly);
    }
}
