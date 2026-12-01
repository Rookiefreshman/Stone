package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Ledger;
import com.stone.warehouse.domain.WarehouseModel.Stock;
import com.stone.warehouse.domain.WarehouseModel.Task;

import static com.stone.warehouse.domain.WarehouseProblem.require;

public enum StockMovement {
    PUTAWAY(true, 1, 0),
    RESERVE(false, 0, 1),
    RELEASE(false, 0, -1),
    MOVE_OUT(false, -1, -1),
    MOVE_IN(true, 1, 0),
    SHIP(false, -1, -1),
    COUNT_ADJUST(false, 1, 0);

    private final boolean destination;
    private final int onHandFactor;
    private final int reservedFactor;

    StockMovement(boolean destination, int onHandFactor, int reservedFactor) {
        this.destination = destination;
        this.onHandFactor = onHandFactor;
        this.reservedFactor = reservedFactor;
    }

    public String locationOf(Task task) {
        return destination ? task.destinationId : task.sourceId;
    }

    Ledger ledger(Stock stock, long quantity) {
        require(quantity > 0 || (this == COUNT_ADJUST && quantity < 0),
                "STOCK_CONFLICT", "库存作业数量必须为正数，盘点调整可为负数");
        Ledger entry = new Ledger();
        entry.locationId = stock.locationId;
        entry.lotId = stock.lotId;
        entry.reason = name();
        entry.deltaOnHand = quantity * onHandFactor;
        entry.deltaReserved = quantity * reservedFactor;
        return entry;
    }
}
