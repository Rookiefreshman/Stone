package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.DocumentState;
import com.stone.warehouse.domain.WarehouseModel.Kind;
import com.stone.warehouse.infrastructure.DocumentRows.AuditRow;
import com.stone.warehouse.infrastructure.DocumentRows.DocumentRow;
import com.stone.warehouse.infrastructure.DocumentRows.LineRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
interface DocumentMapper {
    String DOCUMENT_VIEW = "SELECT d.id, d.warehouse_id, d.kind, d.external_ref, d.source_document_id,"
            + " d.state, d.request_hash, d.created_at FROM document d";

    @Select(DOCUMENT_VIEW + " WHERE d.id = #{id}")
    DocumentRow document(String id);

    @Select(DOCUMENT_VIEW + " WHERE d.warehouse_id = #{warehouseId} AND d.kind = #{kind} AND d.external_ref = #{externalRef}")
    DocumentRow documentByRef(@Param("warehouseId") String warehouseId, @Param("kind") Kind kind,
                              @Param("externalRef") String externalRef);

    @Select(DOCUMENT_VIEW + " WHERE d.warehouse_id = #{warehouseId}"
            + " ORDER BY d.created_at DESC, d.id LIMIT #{limit} OFFSET #{offset}")
    List<DocumentRow> documents(@Param("warehouseId") String warehouseId, @Param("limit") int limit, @Param("offset") int offset);

    @Insert("INSERT INTO document (id, warehouse_id, kind, external_ref, source_document_id, state, request_hash)"
            + " VALUES (#{id}, #{warehouseId}, #{kind}, #{externalRef}, #{sourceDocumentId}, #{state}, #{requestHash})")
    void insertDocument(DocumentRow row);

    @Update("UPDATE document SET state = #{state}"
            + " WHERE id = #{id} AND warehouse_id = #{warehouseId} AND state = #{previousState}")
    int updateState(@Param("id") String id, @Param("warehouseId") String warehouseId,
                    @Param("state") DocumentState state, @Param("previousState") DocumentState previousState);

    @Insert("INSERT INTO document_line (id, document_id, line_no, sku_id, lot_id, source_id, destination_id, quantity)"
            + " VALUES (#{id}, #{documentId}, #{lineNo}, #{skuId}, #{lotId}, #{sourceId}, #{destinationId}, #{quantity})")
    void insertLine(LineRow row);

    @Select("SELECT l.id, l.document_id, l.line_no, l.sku_id, l.lot_id, l.source_id, l.destination_id, l.quantity, b.batch_code"
            + " FROM document_line l LEFT JOIN lot b ON b.id = l.lot_id"
            + " WHERE l.document_id = #{documentId} ORDER BY l.line_no")
    List<LineRow> lines(String documentId);

    @Select("SELECT COALESCE(SUM(quantity), 0) FROM task WHERE document_id = #{documentId} AND lot_id = #{lotId} AND state = 'DONE'")
    long shipped(@Param("documentId") String documentId, @Param("lotId") String lotId);

    @Select("SELECT COALESCE(SUM(l.quantity), 0) FROM document_line l JOIN document d ON d.id = l.document_id"
            + " WHERE d.source_document_id = #{sourceDocumentId} AND l.lot_id = #{lotId} AND d.state != 'CANCELLED'")
    long returning(@Param("sourceDocumentId") String sourceDocumentId, @Param("lotId") String lotId);

    @Select(DOCUMENT_VIEW + " JOIN wave_document wd ON wd.document_id = d.id"
            + " WHERE wd.wave_id = #{waveId} ORDER BY wd.sequence_no")
    List<DocumentRow> waveDocuments(String waveId);

    @Insert("INSERT INTO operation_audit (id, warehouse_id, document_id, task_id, action, detail)"
            + " VALUES (#{id}, #{warehouseId}, #{documentId}, #{taskId}, #{action}, #{detail})")
    void insertAudit(AuditRow row);

    @Select("SELECT id, warehouse_id, document_id, task_id, action, detail, created_at FROM operation_audit"
            + " WHERE document_id = #{documentId} ORDER BY created_at, id")
    List<AuditRow> audits(String documentId);
}
