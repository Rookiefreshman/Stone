package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.DeviceMode;
import com.stone.warehouse.domain.WarehouseModel.DeviceState;
import com.stone.warehouse.domain.WarehouseModel.Lot;
import com.stone.warehouse.domain.WarehouseModel.Master;
import com.stone.warehouse.domain.WarehouseModel.MasterType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MasterTest {
    @Test
    void busyDeviceKeepsItsStateUntilCommandsComplete() {
        Master device = Master.create("device", "warehouse", MasterType.DEVICE, "sim1", "模拟站",
                null, DeviceMode.SIMULATOR);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> device.changeDeviceState(DeviceState.DISABLED, 1));

        assertThat(problem.getCode()).isEqualTo("DEVICE_BUSY");
        assertThat(device.getState()).isEqualTo(DeviceState.ENABLED);
        device.changeDeviceState(DeviceState.DISABLED, 0);
        device.changeDeviceState(DeviceState.DISABLED, 0);
        assertThat(device.getState()).isEqualTo(DeviceState.DISABLED);
        device.changeDeviceState(DeviceState.ENABLED, 0);
        device.changeDeviceState(DeviceState.ENABLED, 0);
        assertThat(device.getState()).isEqualTo(DeviceState.ENABLED);
    }

    @Test
    void batchExpiryIncludesItsLastDayAndCannotBeRewritten() {
        LocalDate expiry = LocalDate.of(2026, 11, 26);
        Lot lot = Lot.register("lot", "sku", "batch-1", expiry);
        assertDoesNotThrow(() -> lot.requireEligibleOn(expiry));
        WarehouseProblem expired = assertThrows(WarehouseProblem.class,
                () -> lot.requireEligibleOn(expiry.plusDays(1)));
        assertThat(expired.getCode()).isEqualTo("BATCH_EXPIRED");
        WarehouseProblem conflict = assertThrows(WarehouseProblem.class,
                () -> lot.validateExpiry(expiry.plusDays(1)));
        assertThat(conflict.getCode()).isEqualTo("INVALID_EXPIRY");
        assertThat(lot.expiresOn).isEqualTo(expiry);
        assertDoesNotThrow(() -> lot.validateExpiry(null));
        Lot undated = Lot.register("undated", "sku", "batch-2", null);
        assertDoesNotThrow(() -> undated.requireEligibleOn(expiry.plusYears(10)));
    }

    @Test
    void normalizesMasterTextAndRejectsFieldsForAnotherType() {
        Master sku = Master.create("sku", "warehouse", MasterType.SKU, "sku-1", "  商品名称  ",
                null, null);
        assertThat(sku.code).isEqualTo("SKU-1");
        assertThat(sku.name).isEqualTo("商品名称");

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> Master.create("invalid", "warehouse", MasterType.SKU, "sku-2", "商品",
                        null, DeviceMode.SIMULATOR));

        assertThat(problem.getCode()).isEqualTo("INVALID_MASTER");
    }
}
