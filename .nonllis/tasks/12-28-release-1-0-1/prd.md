# 发布 1.0.1 本地补丁版本

Tier: normal

## Goal

将 `1.0.0` 之后已合并到 `origin/main` 的 17 项审计修复（`388834e`，任务 `12-28-daily-audit-remediation`）及 3 项构建/CI 依赖升级正式发布为补丁版本 `1.0.1`：版本号、SCM 标签属性、更新日志和发行文档一致，产出可复验的本地 Maven 分发包 `nonchain-1.0.1.zip` 与附注标签 `v1.0.1`。

## 现状（已核实）

- 最新已发布版本为 `1.0.0`：本地与远端标签 `v1.0.0` 均指向 `c466e38`，`CHANGELOG.md` 顶部为 `[1.0.0]`，全部 POM 版本为 `1.0.0`。
- `v1.0.0` 之后的内容不在任何已发布版本或制品中：
  - `388834e fix: 修复 12-28 审计确认的 17 项问题`（5 项代码问题：重排正文读取超时与中断、超长委派 JSON 与参考资料整项替换、OCR 双重故障异常保留等；12 项测试问题）及归档提交 `df7b79b`，已通过合并提交 `d641135` 进入 `origin/main`。
  - `origin/main` 另有 3 个依赖提交：`maven-source-plugin` 3.3.1→3.5.0、`maven-javadoc-plugin` 3.11.2→3.12.0、`actions/setup-java` 5→6（这两个 Maven 插件新版在本机 `~/.m2` 已有缓存）。
- 本地 `main`（`df7b79b`）落后 `origin/main`（`d641135`）4 个提交、无分叉，`merge-base` 为本地 HEAD，可直接 fast-forward。
- 本地 `build/releases/nonchain-1.0.0.zip` 生成于审计修复之前（12-28 05:05），不含上述修复。
- 发布渠道约束：`docs/overview/release-1.0.md` 明确 1.0 系列采用**本地发行**（父 POM、BOM、11 个库的 POM/主 JAR/sources/javadoc 共 46 个文件打 ZIP + SHA-256），`nonchain-parent/pom.xml` 设置 `maven.deploy.skip=true` 且 `scripts/verify-modules.py` 强制校验部署关闭；不向 Maven Central 或 GitHub Releases 上传制品。
- `scripts/package-release.py` 强制要求 `nonchain-parent/pom.xml` 的 `scm/tag` 等于 `v<version>`，且版本号匹配 `\d+\.\d+\.\d+`；`scripts/verify-modules.py` 强制所有模块、父 POM、BOM、integrations、providers 及 examples（含 `model-only` 独立 BOM 引用）版本一致。
- 工作区存在 5 处与本次发版无关的既有未提交改动（`M .gitignore` 增加 `.openidea/`、`M .nonllis/spec/index.md` 与未跟踪的 `agent-run-context.md` 旧 Java 11 规范、未跟踪的旧任务目录 `12-25-agent-run-context-and-tool-authorization` 和 `12-26-agent-dynamic-context-token-budget`）。fast-forward 到 `origin/main` 只触及 `.github/workflows/ci.yml` 和 `nonchain-parent/pom.xml`，不与这些文件冲突。

## Requirements

- **基线同步**：在保留上述 5 处既有工作区改动的前提下，执行 `git merge --ff-only origin/main` 将本地 `main` 快进到 `d641135`（或实施时已核实的更新 `origin/main`，若有新提交先停下核对）。
- **版本统一 `1.0.0` → `1.0.1`**：修改以下 22 个 POM 文件中的全部 23 处 `<version>1.0.0</version>`（以 `scripts/verify-modules.py` 通过为准）：
  - 根 `pom.xml`；`nonchain-parent/pom.xml`（同时 `<scm><tag>` 改为 `v1.0.1`）；`nonchain-bom/pom.xml`。
  - 11 个库 POM：`nonchain-core`、`nonchain-model`、`nonchain-agent`、`nonchain-workflow`、`nonchain-rag`、`nonchain-document`、`nonchain-testkit`。
  - `providers/nonchain-openai/pom.xml`，以及 `integrations/nonchain-jdbc`、`integrations/nonchain-elasticsearch`、`integrations/nonchain-jtokkit` 的 POM。
  - 示例 POM：`examples/model-only`（自身 version 与 BOM import version 两处）、`examples/integration-tests`、`examples/quickstarts` 及其 5 个子模块（model、openai、agent、workflow、rag）。
- **更新日志**：`CHANGELOG.md` 在 `[1.0.0]` 之前新增 `## [1.0.1] - 2026-12-28`，按 Keep a Changelog 简明列出：
  - 修复：重排响应正文读取超时/中断取消与净化错误；超长委派结果与宿主参考资料的定长替换保护；OCR 读取与进程清理双重失败时保留主异常并附加清理异常（对应 `12-28-daily-audit-remediation`）。
  - 测试与构建：补齐并发默认限时、取消边界识别、负向构造与校验回归；`maven-source-plugin` 升至 3.5.0、`maven-javadoc-plugin` 升至 3.12.0、CI `actions/setup-java` 升至 6。
  - 本地发行说明指向 `nonchain-1.0.1.zip`。
- **文档版本引用同步**（文件名与锚点不变）：
  - `README.md`（标题、发行链接文字、BOM 版本）、`llms.txt`（标题与 Local release 条目）。
  - `docs/README.md`、`docs/overview/installation.md`（标题、分发包引用、BOM `<version>`）、`docs/overview/release-1.0.md`（标题、标签 `v1.0.1`、ZIP 与 `.sha256` 文件名、坐标版本、重建校验命令中的文件名）。
  - `examples/model-only/README.md`（`本例使用 Nonchain 1.0.1`）。
  - 保留历史语义不改：`CHANGELOG.md` 的 `[1.0.0]` 及更早小节、`docs/overview/refactor-1.0.md:72` 的 P7-05 历史里程碑描述。
- **不改动范围**：不修改任何 Java 源码、测试断言、公开 API 或模块依赖方向；保持 `maven.deploy.skip=true` 与根/示例 `maven.install.skip=true` 不变；不部署 Maven Central、不上传 GitHub Release、不使用签名密钥。上述 5 处既有工作区改动保持原样，不纳入任何提交。

## Acceptance Criteria

- [x] 本地 `main` 已包含 `origin/main`（`d641135`），既有 5 处无关工作区改动未被提交或覆盖，`git diff --check` 通过。
- [x] 版本一致性：22 个 POM（23 处 `<version>`）与 `scm/tag` 均为 `1.0.1` / `v1.0.1`；排除 `target/`、`build/`、`.git/` 后，全仓 `1.0.0` 仅残留在 `CHANGELOG.md` 历史小节和 `docs/overview/refactor-1.0.md` 历史里程碑中。
- [x] JDK 21 全量构建与静态检查通过：
  - `mvn -B -ntp -Pcoverage,release clean verify`（根聚合，含 11 库测试、sources 与 javadoc 附件）。
  - `mvn -B -ntp -f nonchain-parent/pom.xml clean verify`（父工程独立构建）。
  - `python3 scripts/verify-modules.py`、`python3 scripts/test_verify_modules.py`、`python3 scripts/test_package_release.py`、`python3 scripts/test_local_docker.py` 全部通过。
- [x] 真实存储集成验证通过且临时容器全部回收：`bash integrations/nonchain-jdbc/test-jdbc.sh -o`（MySQL 8.0、PostgreSQL 17）与 `bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o`（ES 9.5.5）。
- [x] 分发包生成与双层校验通过：`python3 scripts/package-release.py` 生成 `build/releases/nonchain-1.0.1.zip`（46 个 Maven 文件 + `SHA256SUMS`），在 `build/releases/` 执行 `sha256sum -c nonchain-1.0.1.zip.sha256` 及解压后 `sha256sum -c SHA256SUMS` 均通过；包内每个 JAR 的坐标、`pom.properties` 和 Javadoc 标题均为 `1.0.1`。
- [x] 隔离消费验证：在临时目录解压 `nonchain-1.0.1.zip`，使用排除了 `io/github/nondirectional` 项目命名空间的独立 `-Dmaven.repo.local`（复用第三方依赖缓存）构建并运行 `examples/model-only` 及代表性示例，核对实际加载的类来自分发包 `1.0.1` 而非旧本地缓存。
- [x] 独立只读评审通过，按批准范围完成本地工作提交（`chore: release 1.0.1`）与归档；归档不改变 POM/Java 源码树，从该干净 Git 树在独立临时目录重建所得 ZIP 与已验收的 `build/releases/nonchain-1.0.1.zip` 的 SHA-256 逐字节一致，验收记录写入 `build/releases/nonchain-1.0.1-verification.md`（该目录不入 Git）。
- [x] 按批准范围同步远端分支与附注标签（`git push origin main v1.0.1`），不上传任何二进制制品到 Maven Central 或 GitHub Releases。

## 实施验证记录（提交前）

- 基线：`git merge --ff-only origin/main` 将本地 `main` 从 `df7b79b` 快进到 `d641135`（用户批准 PRD 后 `origin/main` 无新提交）。
- 根构建 `mvn -B -ntp -Pcoverage,release clean verify`：BUILD SUCCESS，17 个测试模块共 **1,069** 项测试，0 失败 / 0 错误 / 0 跳过（日志 `/tmp/nonchain-1.0.1-mvn-release.log`）。
- 父工程独立构建 `mvn -B -ntp -f nonchain-parent/pom.xml clean verify`：BUILD SUCCESS，同为 17 模块 **1,069** 项通过，`Model-only: 2 dimensions`（日志 `/tmp/nonchain-1.0.1-parent-verify.log`）。
- Python 检查与打包：`verify-modules.py`（1.0.1，11 JAR、389 类、1,321 公开引用、6,953 字节码引用）、`test_verify_modules.py`（10）、`test_local_docker.py`（6）、`test_package_release.py`（6）全部通过；`package-release.py` 输出 `build/releases/nonchain-1.0.1.zip`（46 个 Maven 文件），首轮 SHA-256 为 `4c9b450bbb7737fd3f41ef3e9a5b4bbc75ca2f51919577ea89da3444af2d3679`（最终以归档 tag 干净树重建核对为准）。
- 真实存储：`test-jdbc.sh -o` MySQL 33+10 与 PostgreSQL 33+10 各 43 项通过（日志 `/tmp/nonchain-1.0.1-jdbc.log`）；`test-elasticsearch.sh -o` 6 项通过（日志 `/tmp/nonchain-1.0.1-es.log`）。nonchain 临时容器全部带 `--rm` 并由退出钩子回收，无残留；期间曾有一个外部进程短寿命容器进入快照后自行销毁，与本任务无关。
- 双层摘要与隔离消费：内层 `SHA256SUMS` 46/46 通过；隔离目录 `/tmp/nonchain-101-consume.uLG8hE` 中剔除 `io/github/nondirectional` 缓存后仅含 1.0.1 制品，`model-only` 离线 `clean verify` 与 `dependency:tree` 通过；自建 BOM 1.0.1 消费应用（依赖 agent/openai/document）离线编译通过，运行时核对 `OpenAICompatibleReranker`、`AgentRuntime`、`ContextAssembler`、`OcrProcess` 的 `CodeSource` 均指向该隔离目录下 `/1.0.1/` JAR。

- 干净源码树预演：从 `d641135` 经 `git archive` 导出独立目录 `/tmp/nonchain-101-clean-pre.NJMltz` 并仅应用本次 29 个产品/文档文件的补丁，离线执行 `mvn -o -B -ntp -Pcoverage,release clean verify` 通过（17 模块 1,069 项测试全过），随后依次运行 `verify-modules.py`、`test_verify_modules.py`、`test_local_docker.py`、`test_package_release.py`（按序执行全部通过，回应评审员关于非 release clean 清空附件后顺序敏感的建议）与 `package-release.py`，所得 ZIP SHA-256 为 `4c9b450bbb7737fd3f41ef3e9a5b4bbc75ca2f51919577ea89da3444af2d3679`，与工作区已验收 ZIP 逐字节一致。隔离消费的 `consumer-run.log` 已更新为最终成功运行的类加载路径记录。
- 独立评审：acp_delegate 独立只读 reviewer，runId `del_76sys2_u4gh`（报告 `/tmp/acp-delegate/del_76sys2_u4gh.out`），结论首行 `DONE PASS`；确认 29 个产品/文档文件范围与证据属实、无 Java 改动、部署跳过与历史引用保留，5 处既有无关改动未被触碰；两条非阻塞建议均已处理或纳入归档后干净树终验。

## Decisions（待批准确认）

- 版本号定为 `1.0.1`（patch 补丁版）：`1.0.0` 之后均为缺陷修复、测试加固与构建插件升级，无新功能或破坏性 API 变更。
- 发布渠道沿用 1.0.0 本地发行规范：本机 `build/releases/nonchain-1.0.1.zip` + SHA-256 清单 + Git 版本标签，不做 Maven Central 部署。
- 推荐推送到 GitHub `origin`：`main` 分支与附注标签 `v1.0.1`（远端已有 `v1.0.0` 标签，推送后团队与下游可见）。若只需本地发布，批准时注明“仅本地、不推送”即可。
