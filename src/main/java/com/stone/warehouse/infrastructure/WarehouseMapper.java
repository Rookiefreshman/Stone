package com.stone.warehouse.infrastructure;

import com.stone.warehouse.domain.WarehouseModel.DeviceState;
import com.stone.warehouse.infrastructure.MasterRows.LotRow;
import com.stone.warehouse.infrastructure.MasterRows.MasterRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
interface WarehouseMapper {
    @Select("SELECT id, code, name FROM warehouse ORDER BY code")
    List<MasterRow> warehouses();

    @Select("SELECT id, code, name FROM warehouse WHERE id = #{id} FOR UPDATE")
    MasterRow lockWarehouse(String id);

    @Insert("INSERT INTO warehouse (id, code, name) VALUES (#{id}, #{code}, #{name})")
    void insertWarehouse(MasterRow row);

    @Select("SELECT id, warehouse_id, code, name FROM sku WHERE warehouse_id = #{warehouseId} ORDER BY code")
    List<MasterRow> skus(String warehouseId);

    @Select("SELECT id, warehouse_id, code, name FROM sku WHERE id = #{id}")
    MasterRow sku(String id);

    @Insert("INSERT INTO sku (id, warehouse_id, code, name) VALUES (#{id}, #{warehouseId}, #{code}, #{name})")
    void insertSku(MasterRow row);

    @Select("SELECT id, warehouse_id, code, name, location_type FROM location"
            + " WHERE warehouse_id = #{warehouseId} ORDER BY code")
    List<MasterRow> locations(String warehouseId);

    @Select("SELECT id, warehouse_id, code, name, location_type FROM location WHERE id = #{id}")
    MasterRow location(String id);

    @Insert("INSERT INTO location (id, warehouse_id, code, name, location_type)"
            + " VALUES (#{id}, #{warehouseId}, #{code}, #{name}, #{locationType})")
    void insertLocation(MasterRow row);

    @Select("SELECT id, warehouse_id, code, name, device_mode, state FROM device"
            + " WHERE warehouse_id = #{warehouseId} ORDER BY code")
    List<MasterRow> devices(String warehouseId);

    @Select("SELECT id, warehouse_id, code, name, device_mode, state FROM device WHERE id = #{id}")
    MasterRow device(String id);

    @Insert("INSERT INTO device (id, warehouse_id, code, name, device_mode, state)"
            + " VALUES (#{id}, #{warehouseId}, #{code}, #{name}, #{deviceMode}, #{state})")
    void insertDevice(MasterRow row);

    @Update("UPDATE device SET state = #{device.state}"
            + " WHERE id = #{device.id} AND warehouse_id = #{device.warehouseId} AND state = #{previousState}")
    int updateDeviceState(@Param("device") MasterRow device, @Param("previousState") DeviceState previousState);

    @Select("SELECT id, sku_id, batch_code, expires_on FROM lot WHERE sku_id = #{skuId} AND batch_code = #{batchCode}")
    LotRow lot(@Param("skuId") String skuId, @Param("batchCode") String batchCode);

    @Select("SELECT id, sku_id, batch_code, expires_on FROM lot WHERE id = #{id}")
    LotRow lotById(String id);

    @Insert("INSERT INTO lot (id, sku_id, batch_code, expires_on) VALUES (#{id}, #{skuId}, #{batchCode}, #{expiresOn})")
    void insertLot(LotRow row);
}
