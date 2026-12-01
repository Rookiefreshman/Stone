package com.stone.warehouse.domain;

import java.util.List;

import static com.stone.warehouse.domain.WarehouseModel.*;

public interface ExecutionRepository {
    Wave wave(String id);
    Wave activeWave(String documentId);
    List<Wave> waves(String warehouseId, int limit, int offset);
    void insertWave(Wave wave);
    void addWaveDocument(String waveId, String documentId, int sequenceNo);
    void updateWave(Wave wave, WaveState previousState);

    Task task(String id);
    List<Task> tasks(String documentId);
    List<Task> queue(String warehouseId, int limit, int offset);
    void insertTask(Task task);
    void updateTask(Task task, TaskState previousState, int previousAttempt);
    int activeCount(String warehouseId, String locationId, String lotId);
    int activeWork(String warehouseId, String locationId, String lotId);

    Command command(String id);
    List<Command> commands(String taskId);
    int activeCommands(String deviceId);
    int unresolvedFailures(String deviceId);
    void insertCommand(Command command);
    void updateCommand(Command command, CommandState previousState);
    CommandEvent event(String commandId, String eventKey);
    List<CommandEvent> events(String commandId);
    void insertEvent(CommandEvent event);
}
