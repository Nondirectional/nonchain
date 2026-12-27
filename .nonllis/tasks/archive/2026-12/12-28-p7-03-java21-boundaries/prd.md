# P7-03 统一 Java 21 根构建和检查模块边界

Tier: large

## Goal

使 1.0 成为仓库唯一的构建和库入口，删除已迁移的六个旧模块。持续检查聚合关系、BOM、真实字节码依赖、公开签名和 Java 版本。

## Requirements

- 依据 `docs/overview/refactor-1.0.md:70,112–131`、`docs/overview/module-boundaries-1.0.md:28–74` 及 `docs/overview/test-migration-1.0.md`。对照 Git 基线 `22c377b351ac63cfca7bb7f05efb9d9909408547` 和原 JDK 11、17、21 报告。仅移除确认未被用户改动的 `chain`、`chain-document`、`chain-example`、`chain-elasticsearch`、`chain-mysql`、`chain-postgres` 所属 295 个版本库文件。保留 0.x 提交、标签、迁移清单与已经迁入新模块的样例，不清理用户文件和忽略目录。
- 根 `pom.xml:1–194` 收敛为只聚合 `nonchain-parent` 的非发布工程。保留 `nonchain-bom` 独立版本管理和 11 个库，示例不参与发布。旧入口和发布配置不得成为默认执行路径。1.0 发布制品在 P7-05 验收。
- `.github/workflows/ci.yml:11–54` 统一在 JDK 21 运行，保留 JaCoCo 的整体和改动覆盖率阈值，报告路径指向 11 个库。更新关联工作流环境和已过期的依赖配置。保持库的普通构建独立于 CI 覆盖率开关。
- 增加可重复执行的本地模块检查。对比 POM、BOM、已打包库的包名与字节码、公开签名。核心无第三方依赖，模型不暴露 Agent 或厂商实现。厂商 SDK、驱动和适配细节只允许出现在对应模块。区分生产代码和仅测试范围的验证依赖。
- 同步模块说明、`examples/model-only/README.md:12` 的根构建说明、路线图和项目规范。用户指南、README、大范围 0.x 文档迁移及旧数据策略留给 P7-04。禁止推送、删除远程版本或动用真实服务。

## Acceptance Criteria

- [x] 295 个旧文件与基线逐字节一致后被删除，六个旧模块退出构建和发布。原始 628 个测试来源均能从基线和三套旧报告复核。无未授权的文件删除。
- [x] 新根和独立父工程 JDK 21 各自干净验证通过，JDK 11 和 17 在构建入口明确拒绝。CI 覆盖 11 个库，JaCoCo 报告有效且整体行覆盖率不低于原有 60% 阈值。
- [x] 包、直接依赖、公开签名与 BOM 满足边界。引入越界依赖、公开类型和旧包的独立反例会失败。打包后独立消费验证通过，应用和测试工具没有混入生产类路径。
- [x] 当前已迁移的测试目标、文档链接、严格编译和必要的回归通过。独立评审、规范和最终复审通过。

## Plan

1. 25 分钟。核实基线、版本库路径与摘要，确认差异均可追溯。运行 `git diff --exit-code 22c377b HEAD -- 'chain*'` 并核对三套基线 XML 与 CSV。
2. 35 分钟。建立模块与公开 API 检查，先验证旧根无法通过，再验证声明和字节码的故障副本。执行 `python3 scripts/verify-modules.py` 和 JDK 21 的 `jdeps`。
3. 30 分钟。统一根 POM，按受控清单移除六个模块，执行 `mvn -o -B -ntp clean verify` 和 JDK 11、17 负例，检查仓库工作区未登记文件不变。
4. 35 分钟。更新 CI 和覆盖率，执行 `mvn -o -B -ntp -Pcoverage clean verify`，核对全部 JaCoCo XML 和 CI 路径。校验配置语法，验证未声明版本库依赖的示例独立消费。
5. 40 分钟。模块文档、迁移清单和规范，干净副本独立父工程、根工程、严格编译、BOM 消费、链接、`git diff --check`。独立评审后更新规范并复审，最后本地提交和归档。
