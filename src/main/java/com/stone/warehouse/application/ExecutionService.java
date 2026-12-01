package com.stone.warehouse.application;

import com.stone.warehouse.domain.ExecutionRepository;
import com.stone.warehouse.domain.WarehouseRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static com.stone.warehouse.application.Inputs.*;
import static com.stone.warehouse.domain.StockMovement.MOVE_IN;
import static com.stone.warehouse.domain.StockMovement.MOVE_OUT;
import static com.stone.warehouse.domain.StockMovement.PUTAWAY;
import static com.stone.warehouse.domain.WarehouseModel.*;
import static com.stone.warehouse.domain.WarehouseProblem.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ExecutionService {
    private final WarehouseRepository repository;
    private final ExecutionRepository executionRepository;
    private final DocumentService documents;
    private final InventoryService inventory;

    public ExecutionService(WarehouseRepository repository, ExecutionRepository executionRepository,
                            DocumentService documents, InventoryService inventory) {
        this.repository = repository;
        this.executionRepository = executionRepository;
        this.documents = documents;
        this.inventory = inventory;
    }

    public Command dispatch(String taskId, String deviceId) {
        Task task = found(executionRepository.task(taskId), "任务");
        Document document = documents.locked(task.documentId);
        task = found(executionRepository.task(taskId), "任务");
        Master device = found(repository.device(deviceId), "设备");
        TaskState previousState = task.getState();
        int previousAttempt = task.getAttempt();
        Command command = task.dispatch(document, device, executionRepository.activeCommands(device.id),
                executionRepository.unresolvedFailures(device.id), UUID.randomUUID().toString());
        if (document.kind == Kind.OUTBOUND || document.kind.movement()) {
            inventory.ensureEligibleBatch(task);
        }
        executionRepository.updateTask(task, previousState, previousAttempt);
        executionRepository.insertCommand(command);
        documents.audit(document, task, "DISPATCH", command.id);
        return executionRepository.command(command.id);
    }

    public Command feedback(String commandId, EventInput input) {
        Command command = found(executionRepository.command(commandId), "设备指令");
        Task task = found(executionRepository.task(command.taskId), "任务");
        Document document = documents.locked(task.documentId);
        command = found(executionRepository.command(commandId), "设备指令");
        CommandEvent event = new CommandEvent();
        event.commandId = commandId;
        event.eventKey = input.eventKey;
        event.eventType = input.eventType;
        event.observedQuantity = input.observedQuantity;
        event.detail = input.detail;
        CommandEvent previous = executionRepository.event(commandId, input.eventKey);
        if (previous != null) {
            previous.requireSame(event);
            return command;
        }
        task = found(executionRepository.task(command.taskId), "任务");
        TaskState previousTaskState = task.getState();
        CommandState previousCommandState = command.getState();
        task.applyEvent(command, document, event);
        executionRepository.insertEvent(event);
        executionRepository.updateCommand(command, previousCommandState);
        if (event.eventType != CommandState.STARTED) {
            executionRepository.updateTask(task, previousTaskState, task.getAttempt());
        }
        if (event.eventType == CommandState.SUCCEEDED) {
            settle(document, task);
        }
        return executionRepository.command(commandId);
    }

    public Task reconcile(String taskId, Reconciliation input) {
        Task task = found(executionRepository.task(taskId), "任务");
        Document document = documents.locked(task.documentId);
        task = found(executionRepository.task(taskId), "任务");
        TaskState previousState = task.getState();
        task.reconcile(document, input.completed, input.observedQuantity);
        executionRepository.updateTask(task, previousState, task.getAttempt());
        if (input.completed) {
            settle(document, task);
        }
        documents.audit(document, task, input.completed ? "CONFIRM_COMPLETED" : "CONFIRM_NO_MOVEMENT", input.reason);
        return executionRepository.task(taskId);
    }

    private void settle(Document document, Task task) {
        if (document.kind.receipt()) {
            inventory.post(task, PUTAWAY);
        } else if (document.kind.movement()) {
            inventory.post(task, MOVE_OUT);
            inventory.post(task, MOVE_IN);
        }
        documents.finishTasks(document);
    }
}
