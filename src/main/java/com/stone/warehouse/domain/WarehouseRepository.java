package com.stone.warehouse.domain;

import java.util.List;

import static com.stone.warehouse.domain.WarehouseModel.*;

public interface WarehouseRepository {
    List<Master> warehouses();
    Master lockWarehouse(String id);
    void insertWarehouse(Master master);
    List<Master> skus(String warehouseId);
    Master sku(String id);
    void insertSku(Master master);
    List<Master> locations(String warehouseId);
    Master location(String id);
    void insertLocation(Master master);
    List<Master> devices(String warehouseId);
    Master device(String id);
    void insertDevice(Master master);
    void updateDeviceState(Master device, DeviceState previousState);

    Lot lot(String skuId, String batchCode);
    Lot lotById(String id);
    void insertLot(Lot lot);
}
