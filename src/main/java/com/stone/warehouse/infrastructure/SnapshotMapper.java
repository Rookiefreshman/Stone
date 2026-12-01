package com.stone.warehouse.infrastructure;

import com.stone.warehouse.infrastructure.SnapshotRows.LineRow;
import com.stone.warehouse.infrastructure.SnapshotRows.SnapshotRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
interface SnapshotMapper {
    String DIFFERENCE = "(l.balance_present = FALSE OR l.ledger_present = FALSE"
            + " OR l.on_hand != l.ledger_on_hand OR l.reserved != l.ledger_reserved)";
    String HEADER_VIEW = "SELECT h.id, h.warehouse_id, h.request_key, h.created_at,"
            + " COUNT(l.snapshot_id) AS row_count,"
            + " COALESCE(SUM(CASE WHEN l.snapshot_id IS NOT NULL"
            + " AND " + DIFFERENCE
            + " THEN 1 ELSE 0 END), 0) AS difference_count"
            + " FROM inventory_reconciliation_snapshot h"
            + " LEFT JOIN inventory_reconciliation_snapshot_line l ON l.snapshot_id = h.id";
    String HEADER_GROUP = " GROUP BY h.id, h.warehouse_id, h.request_key, h.created_at";

    @Select(HEADER_VIEW + " WHERE h.warehouse_id = #{warehouseId} AND h.id = #{id}" + HEADER_GROUP)
    SnapshotRow find(@Param("warehouseId") String warehouseId, @Param("id") String id);

    @Select(HEADER_VIEW + " WHERE h.warehouse_id = #{warehouseId} AND h.request_key = #{requestKey}" + HEADER_GROUP)
    SnapshotRow findByKey(@Param("warehouseId") String warehouseId, @Param("requestKey") String requestKey);

    @Select(HEADER_VIEW + " WHERE h.warehouse_id = #{warehouseId}" + HEADER_GROUP
            + " ORDER BY h.created_at DESC, h.id LIMIT #{limit} OFFSET #{offset}")
    List<SnapshotRow> list(@Param("warehouseId") String warehouseId, @Param("limit") int limit,
                           @Param("offset") int offset);

    @Insert("INSERT INTO inventory_reconciliation_snapshot (id, warehouse_id, request_key)"
            + " VALUES (#{id}, #{warehouseId}, #{requestKey})")
    void insert(@Param("id") String id, @Param("warehouseId") String warehouseId,
                @Param("requestKey") String requestKey);

    @Insert("INSERT INTO inventory_reconciliation_snapshot_line"
            + " (snapshot_id, location_id, lot_id, location_code, sku_code, batch_code,"
            + " balance_present, ledger_present, on_hand, reserved, ledger_on_hand, ledger_reserved)"
            + " SELECT #{id}, r.location_id, r.lot_id, loc.code, sku.code,"
            + " CASE WHEN sku.id IS NOT NULL THEN lot.batch_code ELSE NULL END,"
            + " r.balance_present, r.ledger_present, r.on_hand, r.reserved, r.ledger_on_hand, r.ledger_reserved"
            + " FROM (" + InventoryMapper.RECONCILIATION_VIEW + ") r"
            + " LEFT JOIN location loc ON loc.id = r.location_id AND loc.warehouse_id = #{warehouseId}"
            + " LEFT JOIN lot ON lot.id = r.lot_id"
            + " LEFT JOIN sku ON sku.id = lot.sku_id AND sku.warehouse_id = #{warehouseId}")
    void capture(@Param("id") String id, @Param("warehouseId") String warehouseId);

    String LINES_VIEW = "SELECT l.location_id, l.lot_id, l.location_code, l.sku_code, l.batch_code,"
            + " l.balance_present, l.ledger_present, l.on_hand, l.reserved, l.ledger_on_hand, l.ledger_reserved"
            + " FROM inventory_reconciliation_snapshot_line l"
            + " JOIN inventory_reconciliation_snapshot h ON h.id = l.snapshot_id"
            + " WHERE h.warehouse_id = #{warehouseId} AND h.id = #{id}";

    String DIFFERENCE_FILTER = "<if test='differencesOnly'>AND " + DIFFERENCE + "</if>";

    @Select({"<script>", LINES_VIEW, DIFFERENCE_FILTER,
            "ORDER BY l.location_id, l.lot_id LIMIT #{limit} OFFSET #{offset}", "</script>"})
    List<LineRow> lines(@Param("warehouseId") String warehouseId, @Param("id") String id,
                        @Param("limit") int limit, @Param("offset") int offset,
                        @Param("differencesOnly") boolean differencesOnly);

    @Select({"<script>", LINES_VIEW, DIFFERENCE_FILTER,
            "<if test='afterLocationId != null'>",
            "AND (l.location_id &gt; #{afterLocationId}",
            "OR (l.location_id = #{afterLocationId} AND l.lot_id &gt; #{afterLotId}))",
            "</if>",
            "ORDER BY l.location_id, l.lot_id LIMIT #{limit}", "</script>"})
    List<LineRow> linesAfter(@Param("warehouseId") String warehouseId, @Param("id") String id,
                             @Param("afterLocationId") String afterLocationId,
                             @Param("afterLotId") String afterLotId, @Param("limit") int limit,
                             @Param("differencesOnly") boolean differencesOnly);
}
