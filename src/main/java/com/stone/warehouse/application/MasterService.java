package com.stone.warehouse.application;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import static com.stone.warehouse.domain.WarehouseModel.*;
import static com.stone.warehouse.domain.WarehouseProblem.*;
import static com.stone.warehouse.application.Inputs.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class MasterService {
    private final WarehouseRepository repository;
    private final ExecutionRepository executionRepository;

    public MasterService(WarehouseRepository repository, ExecutionRepository executionRepository) {
        this.repository = repository;
        this.executionRepository = executionRepository;
    }

    public Master create(String warehouseId, MasterType type, MasterInput input) {
        Master master = Master.create(UUID.randomUUID().toString(), warehouseId, type, input.code, input.name,
                input.locationType, input.deviceMode);
        if (type != MasterType.WAREHOUSE) {
            found(repository.lockWarehouse(warehouseId), "仓库");
        }
        switch (type) {
            case WAREHOUSE: repository.insertWarehouse(master); break;
            case SKU: repository.insertSku(master); break;
            case LOCATION: repository.insertLocation(master); break;
            case DEVICE: repository.insertDevice(master); break;
            default: throw new AssertionError(type);
        }
        return master;
    }

    public Master deviceState(String deviceId, DeviceState state) {
        Master device = found(repository.device(deviceId), "设备");
        found(repository.lockWarehouse(device.warehouseId), "仓库");
        device = found(repository.device(deviceId), "设备");
        DeviceState previousState = device.getState();
        device.changeDeviceState(state, executionRepository.activeCommands(device.id));
        repository.updateDeviceState(device, previousState);
        return repository.device(device.id);
    }
}
