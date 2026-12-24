# 发布 0.11.2 版本

## Goal

把 0.11.1 之后已经合并的六项高优先级修复正式发布为 0.11.2：版本号、更新日志、文档引用一致，打 tag 并推送，让已依赖 `io.github.nondirectional:chain:0.11.2` 的下游（work-dispatcher `backend/pom.xml:136`）能拿到正式版本。

## 现状（已核实）

- 当前 `pom.xml` / 各模块 pom 版本为 `0.11.1`，Maven Central 上 `io.github.nondirectional:chain` 最新也是 `0.11.1`。
- 本地 `main` 比 `origin/main` 领先 4 个提交，其中 `b118988` 是 0.11.1 之后的唯一代码改动（六项高优先级修复），其余是 TODO 文档与任务归档。
- 本地 `~/.m2/repository/io/github/nondirectional/chain/0.11.2/` 已有手工安装的 0.11.2 产物（下游在用），但远端仓库无 0.11.2。
- 远端已有 `v0.11.1` 附注标签；本地只有 `v0.11.1`，没有 `v0.11.2`。
- 本机 `~/.gnupg` 只有 `pubring.kbx` / `trustdb.gpg`，`~/.m2/settings.xml` 里配置的签名 key `C667CD69` 无公钥也无私钥，`mvn deploy -Prelease` 无法完成 GPG 签名。

## Requirements

- 版本号 `0.11.1` → `0.11.2`：根 `pom.xml:8` 及 6 个子模块 pom（`chain`、`chain-document`、`chain-elasticsearch`、`chain-example`、`chain-mysql`、`chain-postgres` 的第 9 行）。
- `CHANGELOG.md` 顶部新增 `## [0.11.2] - 2026-12-24`，按 Keep a Changelog 记录 `b118988` 的六项修复：首次对话示例、HTML/Markdown 正文提取、Agent 上下文窗口一致性、失败链路 `error` 状态与 `TraceRuntimeIds.find`、工作流快照深拷贝、图执行默认 1000 步上限。
- 文档中的版本引用 `0.11.1` → `0.11.2`：`README.md`、`docs/overview/{introduction,getting-started,installation}.md`、`docs/examples/overview.md`、`docs/llm/{message,dashscope-llm,vllm}.md`、`docs/elasticsearch/store.md`、`docs/document/readers.md`（与 `d2d2a95` 同一批文件）。
- 不修改任何 Java 代码与契约；`TODO.md` 中「基于 0.11.1 整理」是历史快照说明，保持原文。
- 提交一个发布提交，创建附注标签 `v0.11.2`（message 形如 `nonchain 0.11.2: <摘要>`，对齐 `v0.11.1`），推送 `main` 与 `v0.11.2` 到 `origin`。
- 范围外：无。用户确认 Maven Central 也需要发布，发布流程包含 `mvn deploy -Prelease`。

## Acceptance Criteria

- [x] `grep -rn "0\.11\.1" --include=pom.xml --include="*.md" --exclude-dir=target .` 只剩 `CHANGELOG.md` 的历史条目。
- [x] `CHANGELOG.md` 新增 0.11.2 段落，条目与 `TODO.md` 已完成清单里的六项修复一一对应。
- [x] `mvn -B -ntp clean verify` 全量通过（至少 JDK 21；能跑 JDK 11 时一并跑）。JDK 21 与 JDK 11 各 564 项，0 失败 / 0 错误 / 0 跳过。
- [x] `git tag -n1 v0.11.2` 存在且为附注标签，指向发布提交。
- [x] `git ls-remote origin` 显示 `refs/heads/main` 与 `refs/tags/v0.11.2` 已更新，且 `v0.11.2^{}` 指向发布提交。
- [x] Maven Central：`mvn deploy -Prelease` 成功提交 bundle，Central Portal 中 `io.github.nondirectional:chain:0.11.2` 可见（受 GPG 私钥 `C667CD69` 缺失阻塞时如实报告）。

## Decisions

- 只做仓库侧发布（版本号、日志、文档、tag、推送），不做 Maven Central 部署：签名密钥在本机缺失，且部署到 Central 需要用户另行确认。
- 用户确认后改为包含 Maven Central 发布；GPG 私钥 `C667CD69` 在本机缺失，需先解决签名问题。
- `TODO.md` 的 `0.11.1` 引用不改，保留「基于某版本整理」的历史含义。
- 发布结果：提交 `defcbde74e45d4c06cf55de1c058276ab4d99cc2`（`chore: release 0.11.2`），附注标签 `v0.11.2` 已推至 origin。Central 部署 ID `6671aafa-50eb-474b-bd85-ff35f8c1c650`，状态 `PUBLISHED`；`repo1.maven.org/.../chain/maven-metadata.xml` 最新版本为 `0.11.2`，7 个 artifact 的 pom / jar / sources / javadoc / `.asc` 可访问。
