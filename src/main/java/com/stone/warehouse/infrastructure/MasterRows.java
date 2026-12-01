package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.DeviceMode;
import com.stone.warehouse.domain.WarehouseModel.DeviceState;
import com.stone.warehouse.domain.WarehouseModel.LocationType;

import java.time.LocalDate;

final class MasterRows {
    private MasterRows() {}

    static class MasterRow {
        String id;
        String warehouseId;
        String code;
        String name;
        LocationType locationType;
        DeviceMode deviceMode;
        DeviceState state;
    }

    static class LotRow {
        String id;
        String skuId;
        String batchCode;
        LocalDate expiresOn;
    }
}
