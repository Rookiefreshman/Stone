package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.LocationType;

import java.time.LocalDate;

class StockEntity {
    String locationId;
    String locationCode;
    LocationType locationType;
    String lotId;
    String skuId;
    String skuCode;
    String batchCode;
    LocalDate expiresOn;
    long onHand;
    long reserved;
}
