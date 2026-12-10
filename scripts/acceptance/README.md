# 真实页面与接口边界验收

本目录在实际 Stone 服务和独立数据库上执行验收。运行前先阅读[启动指南](../../docs/startup.md)，准备一个新的专用 MySQL 验收库并执行 schema.sql，再用 mysql profile 启动目标源码构建的 JAR。当前没有新增 DDL。

这些脚本会创建仓库、单据、任务、库存与流水，只能对指定的验收环境运行。主流程使用固定 DEMO 仓和 UAT 单号，运行前该库不能已有已执行的同名流程。API 和异常套件在独立仓库内工作，可以在同一次新库验收中与主流程依序运行。主流程失败重试时先保存现场，再准备新的验收库，不直接重放到已完成的同库或生产库。

## 脚本分工

| 脚本 | 证据范围 |
| --- | --- |
| [warehouse-flow.cjs](warehouse-flow.cjs) | 16 个正常、边界及布局检查点；业务变更通过页面控件，GET 用于状态与库存观察 |
| [exceptions.cjs](exceptions.cjs) | 8 个异常阶段；业务变更通过页面控件，GET 用于状态和库存观察 |
| [ui-driver.cjs](ui-driver.cjs) | 主流程页面操作、响应捕获、录像、截图和结果保存工具 |
| [integer-boundary.cjs](integer-boundary.cjs) | 直接发送 API 请求，验证 quantity、priority 和两类 observedQuantity 拒绝 JSON 浮点输入，单列为接口证据 |

模拟设备回执不能代表实机作业结果。按钮约束不能代替服务端非法请求、重复报文、并发和故障恢复专项。完整矩阵、已知限制与实际结果见[验收记录](../../docs/acceptance/2026-12-10.md)。

## Node、浏览器与录像依赖

实际验收环境使用 Node 24、Playwright 1.62.1 和 Linux Chromium。Java 应用本身不依赖 Node 或 Playwright。下面使用临时工具目录安装测试依赖，不修改项目生产依赖。

```bash
acceptance_tools=$(mktemp -d /tmp/stone-acceptance-tools.XXXXXX)
npm install --prefix "$acceptance_tools" --no-save playwright@1.62.1
export NODE_PATH="$acceptance_tools/node_modules${NODE_PATH:+:$NODE_PATH}"
"$acceptance_tools/node_modules/.bin/playwright" install chromium ffmpeg
export PLAYWRIGHT_CHROMIUM_EXECUTABLE="$(node -p "require('playwright').chromium.executablePath()")"
```

已有可用 Playwright 时可以跳过安装，但仍需能解析 `playwright` 和 `playwright/test`，并具备兼容的 Chromium 及 Playwright 录像 ffmpeg。仅存在系统 ffmpeg 不等于录像依赖已准备完成。若使用现有 Linux 系统 Chromium，可把 `PLAYWRIGHT_CHROMIUM_EXECUTABLE` 指向实际路径，例如 `/usr/bin/chromium`。浏览器的系统动态库按所选环境准备，缺依赖时先处理启动错误。

## 服务及输出配置

服务保持运行，在另一个终端进入仓库根目录，指定实际应用地址和独立输出目录。

```bash
export WMS_UAT_BASE_URL='http://127.0.0.1:18090'
export WMS_UAT_ARTIFACT_DIR="$(mktemp -d /tmp/stone-acceptance-evidence.XXXXXX)"
curl --fail --silent --show-error "$WMS_UAT_BASE_URL/api/warehouses"
```

`WMS_UAT_BASE_URL` 为三套脚本共同使用的地址。主流程工具兼容旧的 `WMS_UAT_URL`，新配置统一使用前者。浏览器路径统一使用 `PLAYWRIGHT_CHROMIUM_EXECUTABLE`，主流程仍兼容 `CHROMIUM_PATH`。输出目录应显式设置，以免与其他验收轮次混用。当前实例的缓存和绝对路径不是长期复现前提。

## 执行修复后的版本

```bash
node scripts/acceptance/integer-boundary.cjs --expect-reject
node scripts/acceptance/warehouse-flow.cjs
node scripts/acceptance/exceptions.cjs
```

必须给整数探针传 `--expect-reject` 才是修复后验收。省略该参数用于在隔离的缺陷基线服务上复现截断，预期错误输入被接受，不能把它作为当前版本的通过命令。探针会准备入库、出库和盘点数据，并可能留下待确认的测试盘点状态；全库统计须按对应测试仓区分，不要求所有验收仓都自动清空任务。

页面脚本不对接口做 route/mock，也不通过隐藏的 API 写请求替代页面点击。整数探针则故意绕过页面原生输入校验，用于验证服务器边界。两类结果分别保存和报告。

## 保存与复核证据

| 文件 | 用途 |
| --- | --- |
| `main-results.json` | 主流程检查点、页面错误与页面写请求记录 |
| `main-identifiers.json` | 主流程仓库、库位、单据及快照身份 |
| `main.webm`、`main-*.png` | 主流程实际页面录像与各检查点截图 |
| `main-frozen.csv`、`main-differences.csv` | 下载内容核对 |
| `edge-latest.json` | 对应异常轮次的目录及结果索引 |
| `edge-*/report.json` | 异常流程、状态、库存和请求证据 |
| `edge-*/flow.webm`、截图、`trace.zip` | 异常流程录像、截图与排查记录 |
| `api-integer-fixed.json` | 四类 JSON 浮点输入拒绝的直接 API 证据 |
| `*-failure.*` | 失败现场，应与修复后通过记录分开保留 |

成功退出只是脚本断言通过的一项信号，还应核对结果文件、预期拒绝的错误码、页面错误、库存与流水，并抽看录像。可用 ffprobe 或播放器读取 WebM；使用本机播放器查看时保持原始录像，转换格式另存文件。数据库直接核对作为另一类证据单独记录，不能冒充页面行为。

每轮保存源码提交、工作区修复说明、JDK、数据库、Node、Playwright 和浏览器版本，以及所用命令和输出目录。录像与截图仅保留合成验收数据，不录入生产凭据或真实客户记录。
