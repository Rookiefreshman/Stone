package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseRepository;
import com.stone.warehouse.domain.WarehouseModel.DeviceState;
import com.stone.warehouse.domain.WarehouseModel.Lot;
import com.stone.warehouse.domain.WarehouseModel.Master;
import com.stone.warehouse.infrastructure.MasterRows.LotRow;
import com.stone.warehouse.infrastructure.MasterRows.MasterRow;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.stream.Collectors;

import static com.stone.warehouse.domain.WarehouseModel.MasterType.DEVICE;
import static com.stone.warehouse.domain.WarehouseModel.MasterType.LOCATION;
import static com.stone.warehouse.domain.WarehouseModel.MasterType.SKU;
import static com.stone.warehouse.domain.WarehouseModel.MasterType.WAREHOUSE;
import static com.stone.warehouse.domain.WarehouseProblem.require;

@Repository
class WarehouseRepositoryImpl implements WarehouseRepository {
    private final WarehouseMapper mapper;

    WarehouseRepositoryImpl(WarehouseMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<Master> warehouses() {
        return mapper.warehouses().stream().map(row -> MasterConverter.toDomain(row, WAREHOUSE))
                .collect(Collectors.toList());
    }

    @Override
    public Master lockWarehouse(String id) {
        MasterRow row = mapper.lockWarehouse(id);
        return row == null ? null : MasterConverter.toDomain(row, WAREHOUSE);
    }

    @Override
    public void insertWarehouse(Master master) {
        mapper.insertWarehouse(MasterConverter.toEntity(master));
    }

    @Override
    public List<Master> skus(String warehouseId) {
        return mapper.skus(warehouseId).stream().map(row -> MasterConverter.toDomain(row, SKU))
                .collect(Collectors.toList());
    }

    @Override
    public Master sku(String id) {
        MasterRow row = mapper.sku(id);
        return row == null ? null : MasterConverter.toDomain(row, SKU);
    }

    @Override
    public void insertSku(Master master) {
        mapper.insertSku(MasterConverter.toEntity(master));
    }

    @Override
    public List<Master> locations(String warehouseId) {
        return mapper.locations(warehouseId).stream().map(row -> MasterConverter.toDomain(row, LOCATION))
                .collect(Collectors.toList());
    }

    @Override
    public Master location(String id) {
        MasterRow row = mapper.location(id);
        return row == null ? null : MasterConverter.toDomain(row, LOCATION);
    }

    @Override
    public void insertLocation(Master master) {
        mapper.insertLocation(MasterConverter.toEntity(master));
    }

    @Override
    public List<Master> devices(String warehouseId) {
        return mapper.devices(warehouseId).stream().map(row -> MasterConverter.toDomain(row, DEVICE))
                .collect(Collectors.toList());
    }

    @Override
    public Master device(String id) {
        MasterRow row = mapper.device(id);
        return row == null ? null : MasterConverter.toDomain(row, DEVICE);
    }

    @Override
    public void insertDevice(Master master) {
        mapper.insertDevice(MasterConverter.toEntity(master));
    }

    @Override
    public void updateDeviceState(Master device, DeviceState previousState) {
        if (device.getState() == previousState) {
            return;
        }
        int changed = mapper.updateDeviceState(MasterConverter.toEntity(device), previousState);
        require(changed == 1, "INVALID_STATE", "设备状态已变化，请刷新后重试");
    }

    @Override
    public Lot lot(String skuId, String batchCode) {
        LotRow row = mapper.lot(skuId, batchCode);
        return row == null ? null : MasterConverter.toDomain(row);
    }

    @Override
    public Lot lotById(String id) {
        LotRow row = mapper.lotById(id);
        return row == null ? null : MasterConverter.toDomain(row);
    }

    @Override
    public void insertLot(Lot lot) {
        mapper.insertLot(MasterConverter.toEntity(lot));
    }
}
