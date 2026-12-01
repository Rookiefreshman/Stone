package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.CommandState;
import com.stone.warehouse.domain.WarehouseModel.TaskState;
import com.stone.warehouse.domain.WarehouseModel.WaveState;
import com.stone.warehouse.infrastructure.ExecutionRows.CommandRow;
import com.stone.warehouse.infrastructure.ExecutionRows.EventRow;
import com.stone.warehouse.infrastructure.ExecutionRows.TaskRow;
import com.stone.warehouse.infrastructure.ExecutionRows.WaveRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
interface ExecutionMapper {
    String WAVE_VIEW = "SELECT w.id, w.warehouse_id, w.code, w.priority, w.state, w.reason, w.created_at"
            + " FROM outbound_wave w";

    @Select(WAVE_VIEW + " WHERE w.id = #{id}")
    WaveRow wave(String id);

    @Select(WAVE_VIEW + " JOIN wave_document wd ON wd.wave_id = w.id"
            + " WHERE wd.document_id = #{documentId} AND w.state != 'CANCELLED'")
    WaveRow activeWave(String documentId);

    @Select(WAVE_VIEW + " WHERE w.warehouse_id = #{warehouseId} ORDER BY w.created_at DESC, w.id"
            + " LIMIT #{limit} OFFSET #{offset}")
    List<WaveRow> waves(@Param("warehouseId") String warehouseId, @Param("limit") int limit,
                        @Param("offset") int offset);

    @Insert("INSERT INTO outbound_wave (id, warehouse_id, code, priority, state, reason)"
            + " VALUES (#{id}, #{warehouseId}, #{code}, #{priority}, #{state}, #{reason})")
    void insertWave(WaveRow wave);

    @Insert("INSERT INTO wave_document (wave_id, document_id, sequence_no) VALUES (#{waveId}, #{documentId}, #{sequenceNo})")
    void addWaveDocument(@Param("waveId") String waveId, @Param("documentId") String documentId,
                         @Param("sequenceNo") int sequenceNo);

    @Update("UPDATE outbound_wave SET state = #{wave.state}, reason = #{wave.reason}"
            + " WHERE id = #{wave.id} AND warehouse_id = #{wave.warehouseId} AND state = #{previousState}")
    int updateWave(@Param("wave") WaveRow wave, @Param("previousState") WaveState previousState);

    String TASK_VIEW = "SELECT t.id, t.warehouse_id, t.document_id, t.line_id, t.lot_id, t.source_id,"
            + " t.destination_id, t.quantity, t.observed_quantity, t.state, t.attempt, b.batch_code"
            + " FROM task t JOIN lot b ON b.id = t.lot_id";

    @Select(TASK_VIEW + " WHERE t.id = #{id}")
    TaskRow task(String id);

    @Select(TASK_VIEW + " WHERE t.document_id = #{documentId} ORDER BY t.line_id, t.lot_id, t.source_id, t.id")
    List<TaskRow> tasks(String documentId);

    @Select(TASK_VIEW + " LEFT JOIN (SELECT wd.document_id, w.priority FROM wave_document wd JOIN outbound_wave w"
            + " ON w.id = wd.wave_id WHERE w.state = 'RELEASED') wp ON wp.document_id = t.document_id"
            + " WHERE t.warehouse_id = #{warehouseId} AND t.state IN ('READY','RUNNING','EXCEPTION')"
            + " ORDER BY CASE WHEN t.state = 'EXCEPTION' THEN 0 WHEN t.state = 'RUNNING' THEN 1 ELSE 2 END,"
            + " COALESCE(wp.priority, 0) DESC, t.created_at, t.id LIMIT #{limit} OFFSET #{offset}")
    List<TaskRow> queue(@Param("warehouseId") String warehouseId, @Param("limit") int limit, @Param("offset") int offset);

    @Insert("INSERT INTO task (id, warehouse_id, document_id, line_id, lot_id, source_id, destination_id,"
            + " quantity, observed_quantity, state, attempt)"
            + " VALUES (#{id}, #{warehouseId}, #{documentId}, #{lineId}, #{lotId}, #{sourceId}, #{destinationId},"
            + " #{quantity}, #{observedQuantity}, #{state}, #{attempt})")
    void insertTask(TaskRow task);

    @Update("UPDATE task SET state = #{task.state}, attempt = #{task.attempt}, observed_quantity = #{task.observedQuantity}"
            + " WHERE id = #{task.id} AND warehouse_id = #{task.warehouseId} AND document_id = #{task.documentId}"
            + " AND state = #{previousState} AND attempt = #{previousAttempt}")
    int updateTask(@Param("task") TaskRow task, @Param("previousState") TaskState previousState,
                   @Param("previousAttempt") int previousAttempt);

    String ACTIVE_TASKS = " FROM task t JOIN document d ON d.id = t.document_id"
            + " WHERE t.warehouse_id = #{warehouseId} AND t.lot_id = #{lotId}"
            + " AND t.state != 'CANCELLED' AND d.state NOT IN ('COMPLETED','CANCELLED')";

    @Select("SELECT COUNT(*)" + ACTIVE_TASKS + " AND d.kind = 'COUNT' AND t.source_id = #{locationId}")
    int activeCount(@Param("warehouseId") String warehouseId, @Param("locationId") String locationId,
                    @Param("lotId") String lotId);

    @Select("SELECT COUNT(*)" + ACTIVE_TASKS + " AND (t.source_id = #{locationId} OR t.destination_id = #{locationId})")
    int activeWork(@Param("warehouseId") String warehouseId, @Param("locationId") String locationId,
                   @Param("lotId") String lotId);

    String COMMAND_VIEW = "SELECT id, task_id, device_id, attempt, state, created_at FROM device_command";

    @Select(COMMAND_VIEW + " WHERE id = #{id}")
    CommandRow command(String id);

    @Select(COMMAND_VIEW + " WHERE task_id = #{taskId} ORDER BY attempt")
    List<CommandRow> commands(String taskId);

    @Select("SELECT COUNT(*) FROM device_command WHERE device_id = #{deviceId} AND state IN ('SENT','STARTED')")
    int activeCommands(String deviceId);

    @Select("SELECT COUNT(*) FROM device_command c JOIN task t ON t.id = c.task_id AND t.attempt = c.attempt"
            + " WHERE c.device_id = #{deviceId} AND c.state = 'FAILED' AND t.state = 'EXCEPTION'")
    int unresolvedFailures(String deviceId);

    @Insert("INSERT INTO device_command (id, task_id, device_id, attempt, state)"
            + " VALUES (#{id}, #{taskId}, #{deviceId}, #{attempt}, #{state})")
    void insertCommand(CommandRow command);

    @Update("UPDATE device_command SET state = #{command.state}"
            + " WHERE id = #{command.id} AND task_id = #{command.taskId} AND attempt = #{command.attempt}"
            + " AND state = #{previousState}")
    int updateCommand(@Param("command") CommandRow command, @Param("previousState") CommandState previousState);

    String EVENT_VIEW = "SELECT command_id, event_key, event_type, observed_quantity, detail FROM command_event";

    @Select(EVENT_VIEW + " WHERE command_id = #{commandId} AND event_key = #{eventKey}")
    EventRow event(@Param("commandId") String commandId, @Param("eventKey") String eventKey);

    @Select(EVENT_VIEW + " WHERE command_id = #{commandId} ORDER BY created_at, event_key")
    List<EventRow> events(String commandId);

    @Insert("INSERT INTO command_event (command_id, event_key, event_type, observed_quantity, detail)"
            + " VALUES (#{commandId}, #{eventKey}, #{eventType}, #{observedQuantity}, #{detail})")
    void insertEvent(EventRow event);
}
