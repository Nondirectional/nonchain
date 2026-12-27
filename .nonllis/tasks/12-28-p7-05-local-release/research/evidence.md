# P7-05 调研

| 依据 | 结论 |
| --- | --- |
| `docs/overview/refactor-1.0.md:68–72,111–130` 和 `docs/overview/module-boundaries-1.0.md:28–83` | 根构建包含全部验收入口，只有 11 个库及父工程、BOM 要安装。P7-05 负责发布制品和干净环境验收。`scripts/verify-modules.py:101–191` 已核对应用的安装与部署开关，还需覆盖库与父 POM 的继承和示例版本。 |
| `pom.xml:5–18`、`nonchain-parent/pom.xml:6–37`、`examples/model-only/pom.xml:6–24` 和 `examples/quickstarts/pom.xml:6–35` | 共 22 个 POM。库、父、BOM 和示例父工程引用 1.0.0 快照，model-only 自身仍为 1.0 快照。应用通过属性跳过安装。 |
| `22c377b:pom.xml:11–36,97–193` | 保留 MIT、项目链接与维护者元数据。旧配置的 GPG 和外部发布需要私有账户，当前只做本地发行，并保留默认跳过远程部署。 |
| `.github/workflows/ci.yml:28–38` | CI 现有根构建和 11 份 JaCoCo 报告。保留原门槛，将源码与文档附件和本地制品校验并入同一构建，不创建远程发布任务。 |
| 构建预演 | 本机 JDK 21、Maven 3.9.16，隔离工程调用 source 3.3.1 和 javadoc 3.11.2 可为 11 个库生成附件。复验需检查文档可阅读、源码与当前树一致、时间戳和压缩包逐字节可重建。 |
| `integrations/nonchain-jdbc/test-jdbc.sh:5–31,49–72`、`integrations/nonchain-elasticsearch/test-elasticsearch.sh:1–25` | JDBC 已通过本地 Unix 套接字固定 daemon，搜索后端脚本仍直接依赖 Docker 默认目标。两者都需要仅使用临时资源、检查退出清理，拒绝远程端点。 |
| `.gitignore` 和 `git show-ref --tags` | build 目录已忽略。只有 v0.11.1 和 v0.11.2 两个历史标签。新标签应在归档及最终验证完成后创建，禁止改写旧标签。 |

## 实施与验收证据

- 版本迁移先触发五项预期失败，包括独立应用版本偏离、父 POM 或 BOM 跳过安装、父工程和子库允许部署。修正后 `python3 -O scripts/test_verify_modules.py` 十项通过。核对 Maven 计算的 22 项有效模型、13 项安装坐标及继承的项目、SCM 和许可信息。默认根构建 1,010 项通过，模块检查核对 388 个 Java 21 类、1,321 项公开类型引用和 6,927 项字节码引用。
- 两份干净根目录使用单独的 Maven 安装目录执行 `mvn -o -B -ntp -Prelease clean install`，逐个核对 33 个 JAR、13 份 POM、240 份生产源码和 179 个公开顶层类型的 API 页面。独立计算所有字节摘要，安装、分发包与校验清单一致。只在测试中使用内置日志实现，纯测试模块跳过空 JAR，不增加应用运行时依赖。
- `python3 -O scripts/test_package_release.py` 六项通过，检查缺失、错配、截断、旧内容、版本及同名输出冲突。覆盖率和发布组合构建也生成相同的 ZIP。离线环境按发行说明的原命令在干净目录完成构建、双层校验及仓库外消费。独立使用分发包能加载全部 11 个库，移除父 POM、BOM、核心库或检索适配器时消费失败。第三方缓存中排除了整个 Nonchain 命名空间。
- 在独立目录按发行说明运行纯模型示例、五组示例的 21 个测试与十个入口，检查运行时路径和五个依赖拒绝反例。保留 0.11.2 及更早版本的全部更新记录。35 页文档均可从索引访问，原 41 个任务和五项最终验收场景保持完整。
- `python3 -O scripts/test_local_docker.py` 六项通过。先用替身发现搜索脚本会向远端目标发出启动命令，统一限制本机 Unix 套接字、回环端口和容器 ID。模拟启动失败、测试失败、非法 ID 及非法端口，核对退出与清理。离线模式使用已缓存镜像。
- 真实测试中 `bash integrations/nonchain-jdbc/test-jdbc.sh -o` 分别在临时 MySQL 8.0 与 PostgreSQL 17 上运行 33 个存储契约和 10 个 Personal Agent 测试，按数据库核对 XML。另在每个实例复跑四轮多用户测试。`bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o` 在独立 Elasticsearch 9.5.5 上六项通过。三个临时容器的 ID 均已回收，测试前后的原有容器集合一致。

## 首评后的复验

- 逐项核对工作流与模块指南，复现旧文档把日常覆盖率命令写成完整 CI 流程的问题。保留独立的覆盖率检查，补上 CI 实际使用的组合构建命令、脚本测试、分发包及摘要校验。重新从 YAML 提取命令，与模块指南和发行说明交叉核对通过。
- 在发布源码副本中直接运行打包命令，删除或截断三个不同库的主包、源码和文档，移走父 POM 或 BOM，修改 SCM 标签或预置冲突文件，均被拒绝。八次并发打包和两次缺少单个输出后的重试均与原包一致。分别改变 ZIP 与包内 JAR，外层与内层校验均能检测到损坏。
