# P1-01 建立 Java 21 模块、BOM 和独立模型应用

Tier: large

## Goal

让 Java 21 使用者通过 BOM 只引入模型接口就能编译并运行本地模型，不加载 Agent 或厂商 SDK。

## Requirements

- 按 `docs/overview/refactor-1.0.md:17` 和 `docs/overview/module-boundaries-1.0.md:28-70` 建立独立的 `nonchain-parent` 构建、11 个库与仅管理版本的 `nonchain-bom`，落实 11 条仓库内依赖。基线 `pom.xml:38-56,108` 在 JDK 21 增加新构建入口，保留迁移期间的旧测试。
- 在 `nonchain-core` 和 `nonchain-model` 提供最小可用的取消信号、向量值和批量向量模型接口。独立 `examples/model-only` 应用导入 BOM，使用宿主实现，不继承项目父 POM。提供验证命令和依赖回归保护。
- 验收后只勾选 P1-01，补充必要的构建规范。聊天协议、实际网络适配、旧入口删除和发布各留给对应路线图条目。不改其他进行中的任务，不推送。

## Acceptance Criteria

- [x] Java 21 独立构建与根构建均通过，项目依赖、BOM 的 11 个坐标、模型与核心类文件版本和 Java 17 的拒绝行为符合设计。原有三组 JDK 回归均通过。
- [x] 核心与向量模型契约测试覆盖成功、取消、无效输入与快照隔离。独立应用只声明无版本的模型库，运行时只解析模型和核心，误引入 Agent 会导致验证失败。
- [x] 在隔离本地仓库中安装后，将消费应用移出多模块构建，仍能独立编译和运行。构建说明、路线图和改动范围检查通过。

## Plan

1. 25 分钟内建立父构建、BOM 和库 POM，按依赖图核对，运行 `mvn -f nonchain-parent/pom.xml validate`。
2. 30 分钟内完成最小接口和测试，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-model -am clean test`。
3. 35 分钟内加入消费应用、依赖限制与说明，运行独立 `clean verify`、临时仓库 `install`、外部应用 `verify dependency:tree`、误引 Agent 与 Java 17 的反例检查。
4. 30 分钟内运行三套根 `mvn -o -B -ntp clean verify`、链接及 `git diff --check`。经独立评审判断规范更新，若有变动重新验证与复审。
