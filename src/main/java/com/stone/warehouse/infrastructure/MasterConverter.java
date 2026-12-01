package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.Lot;
import com.stone.warehouse.domain.WarehouseModel.Master;
import com.stone.warehouse.domain.WarehouseModel.MasterType;
import com.stone.warehouse.infrastructure.MasterRows.LotRow;
import com.stone.warehouse.infrastructure.MasterRows.MasterRow;

final class MasterConverter {
    private MasterConverter() {}

    static Master toDomain(MasterRow row, MasterType type) {
        return Master.restore(row.id, row.warehouseId, type, row.code, row.name,
                row.locationType, row.deviceMode, row.state);
    }

    static MasterRow toEntity(Master master) {
        MasterRow row = new MasterRow();
        row.id = master.id;
        row.warehouseId = master.warehouseId;
        row.code = master.code;
        row.name = master.name;
        row.locationType = master.locationType;
        row.deviceMode = master.deviceMode;
        row.state = master.getState();
        return row;
    }

    static Lot toDomain(LotRow row) {
        return Lot.restore(row.id, row.skuId, row.batchCode, row.expiresOn);
    }

    static LotRow toEntity(Lot lot) {
        LotRow row = new LotRow();
        row.id = lot.id;
        row.skuId = lot.skuId;
        row.batchCode = lot.batchCode;
        row.expiresOn = lot.expiresOn;
        return row;
    }
}
