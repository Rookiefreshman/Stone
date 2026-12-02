# 启动与运行指南

本指南同时说明本轮 OUT-02 和历史归档的获取方式，运行命令及数据库准备相同。OUT-02 的实现来源为 `feature/outbound-allocation-preview`，本轮最终验证与集成状态见[交付记录](delivery-plan.md#2026-12-02-out-02-出库库存预检)。应用为一个 Spring Boot 服务，静态工作台和 API 同源提供，前端不需要单独构建。完整功能及文档入口见[文档清单](index.md)。

## 获取本轮 OUT-02 版本

```bash
git clone --branch feature/outbound-allocation-preview https://github.com/Rookiefreshman/Stone.git Stone-out-02
cd Stone-out-02
git branch --show-current
```

本轮需要查看出库库存预检时使用这组命令。分支名标识本轮实现来源，实际 master 集成及远程引用以交付结果为准。

## 复现历史归档（可选）

下面的方式用于复现 RPT-03 及此前功能，旧标签不包含 OUT-02。与上一组获取命令二选一，分别从目标父目录运行，目录名保持不同。

```bash
git clone --branch wms-rpt03-20261201 https://github.com/Rookiefreshman/Stone.git Stone-rpt03
cd Stone-rpt03
git describe --tags --exact-match
```

按标签克隆得到固定归档。需要继续开发时可从该版本创建自己的分支。归档发布分支为 `release/wms-rpt03-20261201`，旧标签保持原值，`master` 用于后续集成。

## 环境与构建

- Java 8 是源码及运行兼容目标，实际验证使用 JDK 21 编译并设置 release 8，字节码版本为 52。未将这轮结果表述为在 Java 8 JVM 上完成的运行验证。
- 构建使用 Maven，当前实际版本为 3.9.11。首次构建需能够下载 Maven Central 依赖，已有完整缓存时可追加 `-o` 离线构建。
- 使用 MySQL 时需准备 MySQL 5.7 或 8.0，以及用于手动初始化结构的 mysql 客户端。H2 开发模式不依赖单独的数据库服务。

在仓库根目录执行。

```bash
java -version
mvn -version
mvn -B -C -ntp clean verify
```

本轮 OUT-02 已在三库分别通过 57 项测试，旧归档版本的已验证结果为 49 项测试通过。两轮证据分别记录，当前详细结果见[OUT-02 交付记录](delivery-plan.md#2026-12-02-out-02-出库库存预检)。构建生成 `target/stone-warehouse-0.1.0-SNAPSHOT.jar`。归档标签用于版本定位，POM 当前仍使用 `0.1.0-SNAPSHOT`，JAR 文件名与标签名不同。默认测试使用内存 H2，与下面运行时的 H2 文件库分开。

## 本地 H2 启动

```bash
java -jar target/stone-warehouse-0.1.0-SNAPSHOT.jar
```

本机默认地址为 `http://127.0.0.1:8080/`。首次启动自动执行建表文件，H2 数据保存在启动工作目录的 `data/`。应固定在仓库根目录启动，重启后继续使用同一数据目录。源码归档和构建产物不包含运行数据库。

若端口被占用，或在 Cloud 环境中运行，选择空闲应用端口。例如 Cloud 的 8080 为系统保留端口，可使用下列命令覆盖应用端口。

```bash
java -jar target/stone-warehouse-0.1.0-SNAPSHOT.jar --server.port=18090
```

保持服务运行，另开终端执行探测。

```bash
curl --fail --silent --show-error http://127.0.0.1:18090/api/warehouses
```

本机浏览器对应打开 `http://127.0.0.1:18090/`。新库的仓库查询返回 `[]`。以上地址属于运行应用的机器，Cloud 中的个人访问连接按环境的预览或 SSH 配置提供。默认监听地址为 `127.0.0.1`，需要对外提供服务时须按实际部署方式配置监听和入口。

按 `Ctrl+C` 停止服务。保留 `data/` 可以保留本地业务数据，切换源码版本不会自动恢复或回退数据库。

## MySQL 新库

由数据库部署账号准备空库，默认字符集使用 utf8mb4，默认存储引擎使用 InnoDB。下面的 root 仅表示本机建库账号，实际环境使用有相应权限的部署账号。

```bash
mysql -h 127.0.0.1 -P 3306 -u root -p -e 'CREATE DATABASE stone CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;'
mysql -h 127.0.0.1 -P 3306 -u root -p stone < src/main/resources/db/schema.sql
```

确认初建结果为 17 张表，并由部署方提供应用数据库账号。以下 URL 适用于本机开发库，正式连接按目标数据库的 TLS 与时区配置设置。

```bash
export STONE_DB_URL='jdbc:mysql://127.0.0.1:3306/stone?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=UTF-8'
export STONE_DB_USER='stone_app'
read -r -s -p 'Database password: ' STONE_DB_PASSWORD
export STONE_DB_PASSWORD
java -jar target/stone-warehouse-0.1.0-SNAPSHOT.jar --spring.profiles.active=mysql --server.port=18090
```

`STONE_DB_USER` 使用数据库部署方提供的真实账号，密码通过上面的隐藏输入或部署环境注入。`mysql` profile 的 `spring.sql.init.mode` 为 `never`，应用启动不会代替手动建表或升级。数据库连接参数应与业务日期、存储时间及实际展示约定一并核对。

## MySQL 存量库升级

若现库为本项目原有的 15 表结构，先备份并在独立恢复库演练，再执行快照增量。

```bash
mysql -h 127.0.0.1 -P 3306 -u root -p stone < src/main/resources/db/migration/V2__reconciliation_snapshots.sql
```

V2 只新增两张快照表，保留原业务记录，重复执行不会重复建表。它不会修正已存在同名表的字段差异。已经完成 RPT-02、具备正确 17 表结构的库，升级 RPT-03 或本轮 OUT-02 均不需要新的 DDL。更早或来自其他分支的结构先按[数据库升级步骤](database.md#8-mysql-初建与现库升级)比对，不能直接推定兼容。

## 验证业务与对账

1. 打开工作台，点击“载入演示数据”，在入库单上依次审核、收货，派发任务并提交已开始及成功回执。确认库存和流水增加。
2. 按 [README 的闭环步骤](../README.md#走一遍闭环)验证补货、盘点、出库复核发运和原单退货。
3. 进入“库存对账”，保存当前结果，检查历史快照、数量和差异数，分页并下载 CSV。
4. 勾选“只看差异”，检查当前范围及差异 CSV。正常业务闭环通常没有差异，此时空明细和只有表头的差异 CSV 均为正常结果。
5. 保存快照后继续作业，再查看旧快照和新快照，确认旧结果稳定、新结果反映后续变化。

在 OUT-02 开发版本中，可以打开出库草稿或已审核单查看“出库库存预检”，核对需求、可分配量、缺口及库位批次建议。草稿库存足够仍需审核，有效波次成员需通过波次释放。该读取不占库存，实际释放重新校验。此功能不包含在旧归档标签中，接口及验收边界见[本轮设计](iterations/out-02-allocation-preview.md)。

API 的成功探测可读取 `/api/warehouses`。本项目未配置 Actuator，不使用 `/actuator/health` 作为现成的健康检查接口。

## 独立 MySQL 回归

测试会初始化结构并创建大量测试仓和业务记录，应使用独立的 utf8mb4 测试库。应用连接使用 `STONE_DB_*`，测试连接使用 `STONE_TEST_DB_*`，两组配置分别设置。

```bash
export STONE_TEST_DB_URL='jdbc:mysql://127.0.0.1:3306/stone_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&characterEncoding=UTF-8'
export STONE_TEST_DB_USER='stone_test'
read -r -s -p 'Test database password: ' STONE_TEST_DB_PASSWORD
export STONE_TEST_DB_PASSWORD
mvn -B -C -ntp clean verify
```

## 常见启动问题

| 现象 | 核查 |
| --- | --- |
| `mvn` 或 `java` 不存在 | 安装 JDK、Maven，核对 JAVA_HOME 和 PATH |
| Maven 无法下载依赖 | 检查实际仓库网络或已配置的镜像，离线构建需要完整缓存 |
| 端口已占用 | 选择空闲端口，通过 `--server.port` 覆盖 |
| MySQL 提示表不存在 | 核对数据库名称、mysql profile，以及 schema 或 V2 是否已手动执行 |
| MySQL 登录失败 | 核对真实账号、环境密码、允许连接来源及认证和 TLS 参数 |
| H2 提示文件已占用 | 检查是否已有本项目进程使用同一 `data/`，先正常停止对应进程 |
| 重启后看不到原数据 | 核对启动工作目录与 H2 URL，确认使用同一数据库文件 |

当前版本运行于本地信任模式，设备动作由模拟站或人工回执完成。企业 IAM、真实 Agent 接入、设备消息投递及现场容量验收的状态见[交付计划](delivery-plan.md)。
