---
applies-to:
  - "nonchain-*/**"
  - "providers/nonchain-*/**"
  - "integrations/nonchain-*/**"
  - "examples/**"
  - "pom.xml"
---

# Java 21 模块和依赖

1.0 在 JDK 21 上从 `nonchain-parent/pom.xml` 独立构建。迁移期间根 POM 还聚合 0.x 模块，使用 JDK 11 或 17 从根构建成功只说明旧版通过。1.0 模块继承新父 POM，不能继承 0.x 的编译或发布配置。

新增库时同时核对[仓库内依赖图](../../docs/overview/module-boundaries-1.0.md#仓库内依赖图)、父 POM 的模块列表和 [BOM](../../nonchain-bom/pom.xml) 的版本管理。BOM 只列库，不列示例。不要在父 POM 中反向导入继承它的 BOM，否则 Maven 无法解析项目模型。

`core` 只依赖 JDK，厂商 SDK 留在适配器。上层测试可用 `test` 范围依赖 `nonchain-testkit`。例如 Agent 的测试可以使用脚本化模型，模型层自己的测试要用本地实现，因为 `testkit → model` 已存在，反向测试依赖也会造成构建环。

## 构建与消费验证

```sh
mvn -f nonchain-parent/pom.xml clean verify
mvn clean verify
```

修改依赖或版本时再按[独立应用说明](../../examples/model-only/README.md#在仓库外使用)验证本地安装与仓库外消费。应用不继承库的父 POM，导入 BOM 后声明无版本的 `nonchain-model`。多模块项目在仓库内编译成功，仍可能漏装消费方需要的父 POM 或 BOM。

核对 `dependency:tree -Dscope=runtime`。仓库内只允许 `model → core`，不能通过传递依赖引入 Agent、适配器或测试库。新增外部运行库时评估其用途和传递依赖，保留消费应用的 Maven Enforcer 检查。
