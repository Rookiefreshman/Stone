package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseModel.Command;
import com.stone.warehouse.domain.WarehouseModel.CommandEvent;
import com.stone.warehouse.domain.WarehouseModel.CommandState;
import com.stone.warehouse.domain.WarehouseModel.Task;
import com.stone.warehouse.domain.WarehouseModel.TaskState;
import com.stone.warehouse.domain.WarehouseModel.Wave;
import com.stone.warehouse.domain.WarehouseModel.WaveState;
import com.stone.warehouse.infrastructure.ExecutionRows.CommandRow;
import com.stone.warehouse.infrastructure.ExecutionRows.EventRow;
import com.stone.warehouse.infrastructure.ExecutionRows.TaskRow;
import com.stone.warehouse.infrastructure.ExecutionRows.WaveRow;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.stream.Collectors;

import static com.stone.warehouse.domain.WarehouseProblem.require;

@Repository
class ExecutionRepositoryImpl implements ExecutionRepository {
    private final ExecutionMapper mapper;

    ExecutionRepositoryImpl(ExecutionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Wave wave(String id) {
        WaveRow row = mapper.wave(id);
        return row == null ? null : ExecutionConverter.toDomain(row);
    }

    @Override
    public Wave activeWave(String documentId) {
        WaveRow row = mapper.activeWave(documentId);
        return row == null ? null : ExecutionConverter.toDomain(row);
    }

    @Override
    public List<Wave> waves(String warehouseId, int limit, int offset) {
        return mapper.waves(warehouseId, limit, offset).stream()
                .map(ExecutionConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertWave(Wave wave) {
        mapper.insertWave(ExecutionConverter.toEntity(wave));
    }

    @Override
    public void addWaveDocument(String waveId, String documentId, int sequenceNo) {
        mapper.addWaveDocument(waveId, documentId, sequenceNo);
    }

    @Override
    public void updateWave(Wave wave, WaveState previousState) {
        int changed = mapper.updateWave(ExecutionConverter.toEntity(wave), previousState);
        require(changed == 1, "INVALID_STATE", "波次状态已变化，请刷新后重试");
    }

    @Override
    public Task task(String id) {
        TaskRow row = mapper.task(id);
        return row == null ? null : ExecutionConverter.toDomain(row);
    }

    @Override
    public List<Task> tasks(String documentId) {
        return mapper.tasks(documentId).stream().map(ExecutionConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public List<Task> queue(String warehouseId, int limit, int offset) {
        return mapper.queue(warehouseId, limit, offset).stream()
                .map(ExecutionConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertTask(Task task) {
        mapper.insertTask(ExecutionConverter.toEntity(task));
    }

    @Override
    public void updateTask(Task task, TaskState previousState, int previousAttempt) {
        int changed = mapper.updateTask(ExecutionConverter.toEntity(task), previousState, previousAttempt);
        require(changed == 1, "INVALID_STATE", "任务状态或执行轮次已变化，请刷新后重试");
    }

    @Override
    public int activeCount(String warehouseId, String locationId, String lotId) {
        return mapper.activeCount(warehouseId, locationId, lotId);
    }

    @Override
    public int activeWork(String warehouseId, String locationId, String lotId) {
        return mapper.activeWork(warehouseId, locationId, lotId);
    }

    @Override
    public Command command(String id) {
        CommandRow row = mapper.command(id);
        return row == null ? null : ExecutionConverter.toDomain(row);
    }

    @Override
    public List<Command> commands(String taskId) {
        return mapper.commands(taskId).stream().map(ExecutionConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public int activeCommands(String deviceId) {
        return mapper.activeCommands(deviceId);
    }

    @Override
    public int unresolvedFailures(String deviceId) {
        return mapper.unresolvedFailures(deviceId);
    }

    @Override
    public void insertCommand(Command command) {
        mapper.insertCommand(ExecutionConverter.toEntity(command));
    }

    @Override
    public void updateCommand(Command command, CommandState previousState) {
        int changed = mapper.updateCommand(ExecutionConverter.toEntity(command), previousState);
        require(changed == 1, "INVALID_STATE", "指令状态或执行轮次已变化，请刷新后重试");
    }

    @Override
    public CommandEvent event(String commandId, String eventKey) {
        EventRow row = mapper.event(commandId, eventKey);
        return row == null ? null : ExecutionConverter.toDomain(row);
    }

    @Override
    public List<CommandEvent> events(String commandId) {
        return mapper.events(commandId).stream().map(ExecutionConverter::toDomain).collect(Collectors.toList());
    }

    @Override
    public void insertEvent(CommandEvent event) {
        mapper.insertEvent(ExecutionConverter.toEntity(event));
    }
}
