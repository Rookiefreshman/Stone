package com.stone.warehouse.domain;

import com.stone.warehouse.domain.WarehouseModel.Command;
import com.stone.warehouse.domain.WarehouseModel.CommandEvent;
import com.stone.warehouse.domain.WarehouseModel.CommandState;
import com.stone.warehouse.domain.WarehouseModel.DeviceMode;
import com.stone.warehouse.domain.WarehouseModel.Document;
import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.domain.WarehouseModel.Line;
import com.stone.warehouse.domain.WarehouseModel.Master;
import com.stone.warehouse.domain.WarehouseModel.MasterType;
import com.stone.warehouse.domain.WarehouseModel.Task;
import com.stone.warehouse.domain.WarehouseModel.TaskState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExecutionTest {
    @Test
    void invalidCountObservationLeavesTaskAndCommandIntact() {
        Document document = executingDocument(Kind.COUNT);
        Task task = Task.restore("task", "warehouse", document.id, "line", "lot", "B1",
                "source", null, 5, TaskState.RUNNING, 1, null);
        Command command = Command.restore("command", task.id, "device", 1, CommandState.STARTED, null);
        CommandEvent event = new CommandEvent();
        event.commandId = command.id;
        event.eventKey = "finish";
        event.eventType = CommandState.SUCCEEDED;
        event.observedQuantity = -1L;

        WarehouseProblem problem = assertThrows(WarehouseProblem.class, () -> task.applyEvent(command, document, event));

        assertThat(problem.getCode()).isEqualTo("INVALID_OBSERVATION");
        assertThat(task.getState()).isEqualTo(TaskState.RUNNING);
        assertThat(task.getObservedQuantity()).isNull();
        assertThat(command.getState()).isEqualTo(CommandState.STARTED);
    }

    @Test
    void failedTaskMustBeReconciledBeforeStartingANewAttempt() {
        Document document = executingDocument(Kind.INBOUND);
        Line line = Line.restore("line", document.id, 1, "sku", "lot", null, null, "destination", 5);
        Task task = Task.ready("task", document, line, "lot", null, 5);
        Master device = device();
        Command first = task.dispatch(document, device, 0, 0, "first-command");
        CommandEvent failure = new CommandEvent();
        failure.commandId = first.id;
        failure.eventKey = "failure";
        failure.eventType = CommandState.FAILED;
        failure.detail = "设备执行结果待现场核对";
        task.applyEvent(first, document, failure);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> task.dispatch(document, device, 0, 0, "premature-command"));

        assertThat(problem.getCode()).isEqualTo("INVALID_STATE");
        assertThat(task.getState()).isEqualTo(TaskState.EXCEPTION);
        assertThat(task.getAttempt()).isEqualTo(1);
        task.reconcile(document, false, null);
        Command second = task.dispatch(document, device, 0, 0, "second-command");
        assertThat(task.getState()).isEqualTo(TaskState.RUNNING);
        assertThat(task.getAttempt()).isEqualTo(2);
        assertThat(second.attempt).isEqualTo(2);
        assertThat(second.getState()).isEqualTo(CommandState.SENT);
        assertThat(first.getState()).isEqualTo(CommandState.FAILED);
    }

    @Test
    void exhaustedAttemptCounterCannotOverflow() {
        Document document = executingDocument(Kind.INBOUND);
        Task task = Task.restore("task", "warehouse", document.id, "line", "lot", "B1",
                null, "destination", 5, TaskState.READY, Integer.MAX_VALUE, null);

        WarehouseProblem problem = assertThrows(WarehouseProblem.class,
                () -> task.dispatch(document, device(), 0, 0, "overflow-command"));

        assertThat(problem.getCode()).isEqualTo("INVALID_STATE");
        assertThat(task.getState()).isEqualTo(TaskState.READY);
        assertThat(task.getAttempt()).isEqualTo(Integer.MAX_VALUE);
    }

    private Document executingDocument(Kind kind) {
        return Document.restore("document", "warehouse", kind, "REF", null, "hash",
                DocumentState.EXECUTING, null);
    }

    private Master device() {
        return Master.create("device", "warehouse", MasterType.DEVICE, "SIM", "模拟站", null, DeviceMode.SIMULATOR);
    }
}
