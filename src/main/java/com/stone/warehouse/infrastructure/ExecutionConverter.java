package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.Command;
import com.stone.warehouse.domain.WarehouseModel.CommandEvent;
import com.stone.warehouse.domain.WarehouseModel.Task;
import com.stone.warehouse.domain.WarehouseModel.Wave;
import com.stone.warehouse.infrastructure.ExecutionRows.CommandRow;
import com.stone.warehouse.infrastructure.ExecutionRows.EventRow;
import com.stone.warehouse.infrastructure.ExecutionRows.TaskRow;
import com.stone.warehouse.infrastructure.ExecutionRows.WaveRow;

final class ExecutionConverter {
    private ExecutionConverter() {}

    static Wave toDomain(WaveRow row) {
        return Wave.restore(row.id, row.warehouseId, row.code, row.priority, row.state, row.reason, row.createdAt);
    }

    static WaveRow toEntity(Wave wave) {
        WaveRow row = new WaveRow();
        row.id = wave.id;
        row.warehouseId = wave.warehouseId;
        row.code = wave.code;
        row.priority = wave.priority;
        row.state = wave.getState();
        row.reason = wave.getReason();
        return row;
    }

    static Task toDomain(TaskRow row) {
        return Task.restore(row.id, row.warehouseId, row.documentId, row.lineId, row.lotId, row.batchCode,
                row.sourceId, row.destinationId, row.quantity, row.state, row.attempt, row.observedQuantity);
    }

    static TaskRow toEntity(Task task) {
        TaskRow row = new TaskRow();
        row.id = task.id;
        row.warehouseId = task.warehouseId;
        row.documentId = task.documentId;
        row.lineId = task.lineId;
        row.lotId = task.lotId;
        row.sourceId = task.sourceId;
        row.destinationId = task.destinationId;
        row.quantity = task.quantity;
        row.state = task.getState();
        row.attempt = task.getAttempt();
        row.observedQuantity = task.getObservedQuantity();
        return row;
    }

    static Command toDomain(CommandRow row) {
        return Command.restore(row.id, row.taskId, row.deviceId, row.attempt, row.state, row.createdAt);
    }

    static CommandRow toEntity(Command command) {
        CommandRow row = new CommandRow();
        row.id = command.id;
        row.taskId = command.taskId;
        row.deviceId = command.deviceId;
        row.attempt = command.attempt;
        row.state = command.getState();
        return row;
    }

    static CommandEvent toDomain(EventRow row) {
        CommandEvent event = new CommandEvent();
        event.commandId = row.commandId;
        event.eventKey = row.eventKey;
        event.eventType = row.eventType;
        event.observedQuantity = row.observedQuantity;
        event.detail = row.detail;
        return event;
    }

    static EventRow toEntity(CommandEvent event) {
        EventRow row = new EventRow();
        row.commandId = event.commandId;
        row.eventKey = event.eventKey;
        row.eventType = event.eventType;
        row.observedQuantity = event.observedQuantity;
        row.detail = event.detail;
        return row;
    }
}
