# 构建基线

- `413bfc9` 的根 POM 在第 38–56 行列出六个 0.x 模块及 Java 11 编译参数，第 104–115 行说明发布配置。`.github/workflows/ci.yml:13-32` 在 JDK 11、17、21 上从仓库根运行 Maven。
- `docs/overview/module-boundaries-1.0.md:31-70` 约定 11 条直接依赖，`testkit` 依赖 `model`，`agent` 直接使用 `core`，BOM 不提供运行时类。
- `chain/src/main/java/com/non/chain/embedding/EmbeddingModel.java:5-30` 按输入顺序批量生成向量，单条调用委托批量方法。旧向量数组可被调用方修改，查询维度还可能触发额外请求。本次使用不可变向量并从实际结果读取维度。
- Maven 3.9.16，默认 Temurin 21。隔离仓库已验证 Maven 的 `maven.repo.local.tail` 可只读复用现有依赖缓存。JDK 11 和 17 也可在本机运行。
