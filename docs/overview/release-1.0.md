# Nonchain 1.0.0 本地发行说明

本版面向 Java 21。可以从本地标签 `v1.0.0` 构建，也可以使用已生成的 Maven 分发包。此发行流程不向 Maven Central、GitHub 或其他远程仓库上传制品，未附带签名。升级已有应用前先读[破坏性变更和旧数据处理](../migrations/upgrade-1.0.md)。

## 直接使用分发包

分发文件是 `nonchain-1.0.0.zip` 和同目录的 `nonchain-1.0.0.zip.sha256`。ZIP 内含 `SHA256SUMS` 和 Maven 本地仓库布局的 `repository/`。其中只有项目自身的 46 个文件。

| 坐标 | 内容 | 文件数 |
| --- | --- | ---: |
| `io.github.nondirectional:nonchain-parent:1.0.0` | 父 POM | 1 |
| `io.github.nondirectional:nonchain-bom:1.0.0` | 统一 11 个库版本的 BOM | 1 |
| [11 个库](module-boundaries-1.0.md#仓库内依赖图) | 每个库的 POM、主 JAR、`sources` 和 `javadoc` 附件 | 44 |

先核对文件来源。在包含 ZIP 的目录执行以下命令。本例使用 Bash、`sha256sum` 和 `unzip`，每次解压到一个新目录，保留原来的 Maven 本地仓库。

```sh
sha256sum -c nonchain-1.0.0.zip.sha256 &&
work=$(mktemp -d) &&
unzip -q nonchain-1.0.0.zip -d "$work" &&
(cd "$work" && sha256sum -c SHA256SUMS) &&
repo="$work/repository"
```

外层摘要覆盖整个 ZIP，内层逐项校验 46 个文件。校验失败时停止使用并重新取得可信副本。摘要可发现传输损坏，不能单独证明发布者身份。

校验通过后，在同一终端中进入自己的 Maven 应用目录。按[安装说明](installation.md#在应用中导入-bom)导入 BOM 和所需的库，然后执行以下命令。

```sh
mvn -Dmaven.repo.local="$repo" clean verify
mvn -Dmaven.repo.local="$repo" dependency:tree -Dscope=runtime
```

Maven 会把新下载的插件和第三方依赖也放在这个目录。分发包不含这些依赖，首次构建需要可用的依赖仓库或另行准备的缓存。后续命令继续使用同一个 `repo`。需要稳定路径时，选择一个独立的空目录代替临时目录。不要把整个压缩包直接覆盖到已有的 `~/.m2/repository`。

## 从源码重建

只需安装库时可在仓库根目录使用 `mvn clean install`。要生成同样的 ZIP，使用 JDK 21、Maven 3.9 和 Python 3.9 或更高版本，在干净的源码根目录执行以下命令。

```sh
mvn -B -ntp -Prelease clean verify
python3 scripts/verify-modules.py
python3 scripts/test_verify_modules.py
python3 scripts/test_local_docker.py
python3 scripts/test_package_release.py
python3 scripts/package-release.py
(cd build/releases && sha256sum -c nonchain-1.0.0.zip.sha256)
```

`release` 在默认构建上附加源码和 API 文档。`mvn -Prelease clean install` 会把附件一并安装到本地 Maven 仓库。根聚合工程和示例参与验证，跳过安装。所有项目默认跳过部署。CI 同时开启 `coverage,release`，保留原有 JaCoCo 报告和模块检查。

[打包脚本](../../scripts/package-release.py)从各库的 `target/` 和项目 POM 取包，核对坐标、类文件、源码和文档。输出位于 `build/releases/`，不纳入 Git。版本相同且内容一致时可以重复执行。原输出不同则停止，先核对工具链、源码和已有发行物，在独立目录重建并比较摘要。

复验时使用同一套 JDK、Maven、Python 和第三方依赖，在两份干净源码中分别执行以上命令。在第二份源码的 `build/releases` 目录内，用第一份源码产生的校验文件核对第二份 ZIP，例如 `sha256sum -c /tmp/first/build/releases/nonchain-1.0.0.zip.sha256`。跨工具链版本的 Javadoc 和字节码可能有差异。

## 集成验证

默认构建使用合成输入、进程内数据和回环服务。另用本机 Docker Unix 套接字在一次性容器中验证持久化和检索。准备好镜像和 Maven 缓存后，从源码根目录执行以下命令。

```sh
bash integrations/nonchain-jdbc/test-jdbc.sh -o
bash integrations/nonchain-elasticsearch/test-elasticsearch.sh -o
```

`-o` 同时禁止 Docker 拉取镜像和 Maven 联网解析依赖。缺少镜像时先准备 `mysql:8.0`、`postgres:17-alpine` 和 `docker.elastic.co/elasticsearch/elasticsearch:9.5.5`。脚本只连接为本次验证分配的回环端口。详见 [JDBC 验证](../../integrations/nonchain-jdbc/README.md#验证)、[Elasticsearch 验证](../../integrations/nonchain-elasticsearch/README.md#实例验证)和[五项多用户场景](../../examples/integration-tests/README.md#检查哪些结果)。

最后在独立应用目录使用上面的分发包，核对实际运行时类路径。可用[纯模型应用](../../examples/model-only/README.md#在仓库外使用)验证仅引入模型时的传递依赖，再按[十个示例](../../examples/quickstarts/README.md)选择 Agent、工作流和检索组合。
