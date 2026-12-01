package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.CommandState;
import com.stone.warehouse.domain.WarehouseModel.TaskState;
import com.stone.warehouse.domain.WarehouseModel.WaveState;

import java.time.LocalDateTime;

final class ExecutionRows {
    private ExecutionRows() {}

    static class WaveRow {
        String id;
        String warehouseId;
        String code;
        int priority;
        WaveState state;
        String reason;
        LocalDateTime createdAt;
    }

    static class TaskRow {
        String id;
        String warehouseId;
        String documentId;
        String lineId;
        String lotId;
        String batchCode;
        String sourceId;
        String destinationId;
        long quantity;
        Long observedQuantity;
        TaskState state;
        int attempt;
    }

    static class CommandRow {
        String id;
        String taskId;
        String deviceId;
        int attempt;
        CommandState state;
        LocalDateTime createdAt;
    }

    static class EventRow {
        String commandId;
        String eventKey;
        CommandState eventType;
        Long observedQuantity;
        String detail;
    }
}
