package com.stone.warehouse.infrastructure;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

import static com.stone.warehouse.domain.WarehouseModel.MAX_STOCK_QUANTITY;

@Mapper
interface InventoryMapper {
    String STOCK_VIEW = "SELECT s.location_id, s.lot_id, s.on_hand, s.reserved,"
            + " l.code AS location_code, l.location_type, b.sku_id, b.batch_code, b.expires_on, k.code AS sku_code"
            + " FROM stock s JOIN lot b ON b.id = s.lot_id JOIN location l ON l.id = s.location_id"
            + " JOIN sku k ON k.id = b.sku_id";
    String VALID_BALANCE = "#{stock.reserved} >= 0 AND #{stock.onHand} >= #{stock.reserved}"
            + " AND #{stock.onHand} <= " + MAX_STOCK_QUANTITY;

    @Select(STOCK_VIEW + " WHERE l.warehouse_id = #{warehouseId}"
            + " ORDER BY l.code, k.code, b.batch_code LIMIT #{limit} OFFSET #{offset}")
    List<StockEntity> stocks(@Param("warehouseId") String warehouseId, @Param("limit") int limit, @Param("offset") int offset);

    @Select("SELECT location_id, lot_id, on_hand, reserved FROM stock WHERE location_id = #{locationId} AND lot_id = #{lotId}")
    StockEntity stock(@Param("locationId") String locationId, @Param("lotId") String lotId);

    @Select({"<script>", STOCK_VIEW, "WHERE b.sku_id = #{skuId} AND l.location_type != 'QUARANTINE'",
            "AND l.warehouse_id = #{warehouseId} AND k.warehouse_id = #{warehouseId}",
            "AND (b.expires_on IS NULL OR b.expires_on &gt;= #{today}) AND s.on_hand &gt; s.reserved",
            "<if test='lotId != null'>AND b.id = #{lotId}</if>",
            "<if test='sourceId != null'>AND l.id = #{sourceId}</if>",
            "ORDER BY CASE WHEN b.expires_on IS NULL THEN 1 ELSE 0 END, b.expires_on, b.batch_code, l.code, l.id, b.id", "</script>"})
    List<StockEntity> candidates(@Param("warehouseId") String warehouseId, @Param("skuId") String skuId, @Param("lotId") String lotId,
                                 @Param("sourceId") String sourceId, @Param("today") LocalDate today);

    @Insert("INSERT INTO stock (location_id, lot_id, on_hand, reserved)"
            + " SELECT #{stock.locationId}, #{stock.lotId}, #{stock.onHand}, #{stock.reserved}"
            + " WHERE " + VALID_BALANCE)
    int insertStock(@Param("stock") StockEntity stock);

    @Update("UPDATE stock SET on_hand = #{stock.onHand}, reserved = #{stock.reserved}"
            + " WHERE location_id = #{stock.locationId} AND lot_id = #{stock.lotId}"
            + " AND on_hand = #{previousOnHand} AND reserved = #{previousReserved} AND " + VALID_BALANCE)
    int updateStock(@Param("stock") StockEntity stock, @Param("previousOnHand") long previousOnHand,
                    @Param("previousReserved") long previousReserved);

    @Insert("INSERT INTO inventory_ledger (id, warehouse_id, task_id, location_id, lot_id, reason, delta_on_hand, delta_reserved)"
            + " VALUES (#{id}, #{warehouseId}, #{taskId}, #{locationId}, #{lotId}, #{reason}, #{deltaOnHand}, #{deltaReserved})")
    void insertLedger(LedgerEntity ledger);

    @Select("SELECT a.id, a.warehouse_id, a.task_id, a.location_id, a.lot_id, a.reason,"
            + " a.delta_on_hand, a.delta_reserved, a.created_at, b.batch_code"
            + " FROM inventory_ledger a JOIN lot b ON b.id = a.lot_id WHERE a.warehouse_id = #{warehouseId}"
            + " ORDER BY a.created_at DESC, a.id LIMIT #{limit} OFFSET #{offset}")
    List<LedgerEntity> ledger(@Param("warehouseId") String warehouseId, @Param("limit") int limit, @Param("offset") int offset);

    String RECONCILIATION_VIEW = "SELECT d.location_id, d.lot_id, (s.location_id IS NOT NULL) AS balance_present,"
            + " (g.entry_count IS NOT NULL) AS ledger_present,"
            + " COALESCE(s.on_hand, 0) AS on_hand, COALESCE(s.reserved, 0) AS reserved,"
            + " COALESCE(g.ledger_on_hand, 0) AS ledger_on_hand, COALESCE(g.ledger_reserved, 0) AS ledger_reserved"
            + " FROM (SELECT s.location_id, s.lot_id FROM stock s JOIN location l ON l.id = s.location_id"
            + " WHERE l.warehouse_id = #{warehouseId}"
            + " UNION SELECT location_id, lot_id FROM inventory_ledger WHERE warehouse_id = #{warehouseId}) d"
            + " LEFT JOIN (SELECT s.location_id, s.lot_id, s.on_hand, s.reserved"
            + " FROM stock s JOIN location l ON l.id = s.location_id WHERE l.warehouse_id = #{warehouseId}) s"
            + " ON s.location_id = d.location_id AND s.lot_id = d.lot_id"
            + " LEFT JOIN (SELECT location_id, lot_id, SUM(delta_on_hand) AS ledger_on_hand,"
            + " SUM(delta_reserved) AS ledger_reserved, COUNT(*) AS entry_count FROM inventory_ledger"
            + " WHERE warehouse_id = #{warehouseId} GROUP BY location_id, lot_id) g"
            + " ON g.location_id = d.location_id AND g.lot_id = d.lot_id";

    @Select(RECONCILIATION_VIEW + " ORDER BY d.location_id, d.lot_id LIMIT #{limit} OFFSET #{offset}")
    List<InventoryReconciliationRow> reconciliation(@Param("warehouseId") String warehouseId,
                                                   @Param("limit") int limit, @Param("offset") int offset);
}
