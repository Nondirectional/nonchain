# JDBC 会话与运行记录

应用使用 JDK 21，导入 [Nonchain BOM](../../nonchain-bom/pom.xml) 后依赖 `io.github.nondirectional:nonchain-jdbc`。另配与数据库对应的驱动和连接池。库不会创建、关闭连接池或从环境查找连接信息。

| 数据库 | 方言 | 验证过的驱动 |
| --- | --- | --- |
| MySQL 8.0，InnoDB | `JdbcDialect.MYSQL` | `com.mysql:mysql-connector-j:9.2.0` |
| PostgreSQL 17 | `JdbcDialect.POSTGRESQL` | `org.postgresql:postgresql:42.7.7` |

## 接入

以下代码使用 `io.github.nondirectional.nonchain.jdbc`、`io.github.nondirectional.nonchain.agent` 下的公开类型。把部署连接和应用连接都指向同一个专用 schema。部署时调用一次 `initialize`，应用启动后复用 `JdbcStores` 和 `AgentRuntime`。

```java
class History {
    void initialize(javax.sql.DataSource setup, JdbcDialect dialect) {
        new JdbcStores(setup, dialect).createTables();
    }

    AgentRuntime runtime(JdbcStores stores) {
        return AgentRuntime.builder()
                .sessionStore(stores.sessions())
                .telemetry(Telemetry.metadata(stores.traces()))
                .build();
    }

    Optional<RunTrace> replay(JdbcStores stores, AgentSpec spec,
                              RunRequest request, RunResult result) {
        return stores.traces().find(SessionKey.of(spec, request), result.runId());
    }
}
```

宿主先鉴权，再构造请求。回放也必须根据当前已鉴权的租户、用户、Agent 和会话构造 `SessionKey`。运行 ID 不能代替这四项身份。

停机时先停止接收请求。`AgentRuntime.close()` 只停止新的运行。等已进入的 `start` 返回并收齐句柄，确认所有同步调用与异步句柄都已结束，再由宿主释放连接池，避免中断会话提交或 Trace 保存。见[运行时的关闭顺序](../../nonchain-agent/README.md#关闭运行时与复用资源)。

- `createTables()` 按需创建 `nonchain_session_v1`、`nonchain_batch_v1` 和 `nonchain_trace_v1`。不迁移旧表，也不会修正同名表的错误结构。MySQL 建表有隐式提交，初始化中断后需检查表结构再重试。应用运行期间只需这三张表的读写权限。
- 数据源每次提供独立、初始自动提交的连接。不能绑定外层事务。每次操作使用读已提交隔离级别，成功提交或成功回滚后恢复原设置并归还连接。连接池负责淘汰失效连接。宿主配置超时、传输保护、加密和保留期限。
- `sessions().load(key)` 返回版本和完整历史。`sessions().append(key, version, entries)` 一次写入一个完整交互批次。`clear(key, version)` 删除该键的会话批次，保留版本和 Trace。两种操作成功都返回原版本加一。使用上述运行时已自动追加，无须再次写入。
- 只有 `SessionConflictException` 能确认版本冲突导致本批未提交。`JdbcException` 可能发生在数据库提交之后。应先回查版本、历史及宿主的操作记录，切勿自动重跑模型或有副作用的工具。缺失批次、错误归属和非法编码都会报错。
- 会话包含真实交互，和脱敏的 Trace 分开存储。Trace 只保存交付的完整运行树，默认示例仅录制元数据。会话写入与 Trace 保存是两次独立操作。清空历史不会抹除另行保留的运行记录。数据库中的原始键和 JSON 都需要访问控制。

## 验证

在仓库根目录运行。第一条命令使用 H2 做离线回归。第二条只接受本机 Docker 的 Unix 套接字，拒绝 SSH 和 TCP 上下文。脚本创建临时 MySQL 和 PostgreSQL，分配回环端口与一次性账号，在每个实例上运行 33 项会话、Trace、并发和故障测试及 10 项[多用户综合验收](../../examples/integration-tests/README.md)，最后停止本次创建的容器。

```sh
mvn -B -f nonchain-parent/pom.xml -pl :nonchain-jdbc -am clean verify
bash integrations/nonchain-jdbc/test-jdbc.sh
```

可向脚本传入 Maven 参数。使用 `-o` 或 `--offline` 时不拉取镜像，需提前缓存 Maven 依赖、`mysql:8.0` 和 `postgres:17-alpine`。脚本只连接自己创建的临时实例，不读取应用数据库配置。
