# P7-05 验证发布制品并完成 1.0.0 本地发布

Tier: large

## Goal

从干净源码构建可复验、可在仓库外使用的 Nonchain 1.0.0 正式版本，本机保留 Maven 分发包、校验清单与 Git 版本标记。

## Requirements

- 按 `docs/overview/refactor-1.0.md:72,111–130` 及末尾五项场景、`docs/overview/module-boundaries-1.0.md:28–83`、`scripts/verify-modules.py`。将根、父 POM、BOM、库和示例中的项目版本统一为 `1.0.0`。修正安装说明与索引中的快照引用。沿用 `22c377b:pom.xml:11–36` 中项目 URL、MIT 许可、开发者与 SCM 元数据。
- 为本地发布构建生成主 JAR、源码与 Javadoc，保留编译、测试和文档错误检查。根与示例不安装，父 POM 和 BOM 不生成假 JAR。项目的所有发布模块默认跳过部署。让 `.github/workflows/ci.yml:28–38` 在原有覆盖率和模块检查中验证 release 附件与分发包，不增加上传步骤。提供可重建的 Maven 仓库布局分发包和 SHA-256 清单，明确验证方法和当前分发渠道。
- 对照 `integrations/nonchain-jdbc/test-jdbc.sh:5–30` 与 `integrations/nonchain-elasticsearch/test-elasticsearch.sh:1–23`，在本地 Unix 套接字、回环随机端口和独立临时容器执行真实存储验证。验证错误路径、真实测试执行数和资源清理，不访问已有存储或外部模型。
- 核对契约、全量构建、示例和独立 Maven 消费，更新 `CHANGELOG.md:1–7`、发布说明、路线图与规范。本地工作提交和归档成功后验证最终提交，创建带说明的本地 `v1.0.0` 标签，不覆盖已有标签。
- 用户要求完成全部重构并自行决策。发布边界是本地可安装的通用 Maven 制品、文档和标签。保留既有工作区内容和其他任务，不向远端发送数据、不推送、不使用签名密钥或远程账户，不把本地发布标记为 Maven Central 已上线。

## Acceptance Criteria

- [x] 干净 JDK 21 根与父构建、覆盖率、严格编译、模块检查和五组示例均通过。JDK 11、17 正确拒绝。核对 41 项路线图及 628 项原始行为的去向。
- [x] MySQL、PostgreSQL、Elasticsearch 的真实临时实例上重复验证版本、归属、并发和检索，包含 Personal Agent 组合验收。错误地址不得触发真实服务连接或容器创建，结束后临时资源已回收。
- [x] 11 个库各有主 JAR、源码、Javadoc 和 POM，另含父 POM 与 BOM。验证发布包只含应有条目、版本和元数据，校验和完整，两次独立构建制品一致。通过隔离 Maven 仓库从打包产物独立消费全部库，执行模型、十个示例和依赖拒绝用例。
- [x] 变更记录、版本、安装命令、链接、模块图与可执行示例一致，明确本地发布渠道。独立评审、规范核对与复审通过，归档前无未验证的产品改动。

## Plan

1. 35 分钟。统一版本和元数据，检查 `mvn -o -B -ntp clean verify`、POM、版本引用与 `python3 scripts/verify-modules.py`。运行 `python3 scripts/test_verify_modules.py` 核实发布、继承与库边界。
2. 40 分钟。配置发布构建与取包方式。执行 `mvn -o -B -ntp -Prelease clean install`，验证文档、源码、归档内容和错误输入。以固定环境重建比对摘要。运行 `python3 scripts/package-release.py` 和对应回归测试。
3. 40 分钟。统一真实集成测试的本机边界，运行 `bash integrations/nonchain-jdbc/test-jdbc.sh -o`、`bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o`、脚本语法与失败路径，核对实例清理。
4. 40 分钟。验证隔离 Maven 消费、由 BOM 统一管理版本的多模块编译与运行、示例、运行时依赖和完整安装命令。用 `mvn -o clean verify dependency:tree` 检查实际类路径，确认损坏或缺失制品被拒绝。
5. 35 分钟。更新变更日志、安装、索引、发布说明、路线图。运行 `bash examples/quickstarts/run.sh 04 -o`，验证 Markdown、锚点、片段、发布命令和 `git diff --check`。
6. 45 分钟。干净副本重跑根和父工程、JaCoCo、发布构建、真实存储、严格编译、迁移、消费、命令与摘要。比对 `mvn -Pcoverage clean verify`、`mvn -Pcoverage,release clean verify` 与发布测试清单。独立评审、修正后复验，更新规范并独立终审。
7. 30 分钟。本地提交、归档，核对最终 Git 树，重建可校验的本地发布包与本地标签。复核 `git rev-parse`、`git status`、`sha256sum -c` 与最终使用路径。
