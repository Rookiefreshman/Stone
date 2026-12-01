package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.ReconciliationSnapshot;
import com.stone.warehouse.domain.ReconciliationSnapshotLine;
import com.stone.warehouse.domain.ReconciliationSnapshotRepository;
import com.stone.warehouse.infrastructure.SnapshotRows.SnapshotRow;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.stream.Collectors;

@Repository
class SnapshotRepositoryImpl implements ReconciliationSnapshotRepository {
    private final SnapshotMapper mapper;

    SnapshotRepositoryImpl(SnapshotMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ReconciliationSnapshot find(String warehouseId, String id) {
        SnapshotRow row = mapper.find(warehouseId, id);
        return row == null ? null : SnapshotConverter.toDomain(row);
    }

    @Override
    public ReconciliationSnapshot findByKey(String warehouseId, String requestKey) {
        SnapshotRow row = mapper.findByKey(warehouseId, requestKey);
        return row == null ? null : SnapshotConverter.toDomain(row);
    }

    @Override
    public List<ReconciliationSnapshot> list(String warehouseId, int limit, int offset) {
        return mapper.list(warehouseId, limit, offset).stream()
                .map(SnapshotConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insert(String id, String warehouseId, String requestKey) {
        mapper.insert(id, warehouseId, requestKey);
    }

    @Override
    public void capture(String id, String warehouseId) {
        mapper.capture(id, warehouseId);
    }

    @Override
    public List<ReconciliationSnapshotLine> lines(String warehouseId, String id, int limit, int offset,
                                                  boolean differencesOnly) {
        return mapper.lines(warehouseId, id, limit, offset, differencesOnly).stream()
                .map(SnapshotConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public List<ReconciliationSnapshotLine> linesAfter(String warehouseId, String id,
                                                     String afterLocationId, String afterLotId, int limit,
                                                     boolean differencesOnly) {
        return mapper.linesAfter(warehouseId, id, afterLocationId, afterLotId, limit, differencesOnly).stream()
                .map(SnapshotConverter::toDomain).collect(Collectors.toList());
    }
}
