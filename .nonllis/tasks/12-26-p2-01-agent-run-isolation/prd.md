# P2-01 拆分共享定义与单次运行

Tier: large

## Goal

让多个用户复用同一份 Agent 定义和运行时，给每次请求分配独立的身份范围、运行标识、会话快照、模型输入和步骤结果。

## Requirements

- 按 `docs/overview/refactor-1.0.md:25,151-188,249` 建立 `AgentSpec`、`AgentRuntime`、`RunRequest`、`Session`、`Run`、`Step` 和 `RunResult`。先打通单轮调用和终态基础，后续循环继续使用同一执行入口。
- 按 `docs/overview/module-boundaries-1.0.md:30,50-54` 将通用运行标识放在 `nonchain-core`，其余放在 `nonchain-agent`。只以测试范围依赖 Testkit。身份来自已认证宿主，模型消息不含身份或运行元数据。保留实时取消、私密标记和未知用量。
- 对照 `docs/examples/target-api-1.0.md:79-87,114-139` 验证同名会话的并发隔离，提供可执行的最小示例和迁移进度。验收后只勾选 P2-01。
- 排除 P2-02 起的多轮与流式、控制句柄、事件和 Trace、线程池生命周期、P3 工具与授权、P4 会话存储与长期记忆，以及 0.x 改动、真实服务和发布。本项没有单独分配的 0.x 测试行。

## Acceptance Criteria

- [x] 同一个 AgentSpec、Runtime 和模型同时执行两个用户在同租户的同名会话请求。用屏障确认实际重叠，输入、用量、输出、运行 ID 和步骤互相独立。
- [x] 定义与请求不会随构建器变化，步骤和会话保存快照。身份、会话和正文不进入普通诊断。无效的身份或角色在发送前拒绝。
- [x] 已取消的请求零发送，一次运行取消或模型抛出异常不会污染另一次。响应未正常停止时不得报告成功。失败保留 ID 和安全详情，用量未知时不补零。
- [x] 最小示例、严格编译、依赖边界、并发重跑、文档及三套根构建通过。

## Plan

1. 30 分钟内建立运行标识、共享定义、身份请求和会话值对象，运行 `mvn -f nonchain-parent/pom.xml -pl :nonchain-agent -am clean test`。
2. 35 分钟内实现按次运行与单步分发，运行模型、Agent 正常与异常测试。
3. 35 分钟内加入跨用户并发和取消验证，重复执行 `RunIsolationTest`，编译运行文档示例，检查 `jdeps`。
4. 35 分钟内执行 `clean verify`、三套 JDK 隔离构建、规范与链接检查、`git diff --check` 和独立评审。
