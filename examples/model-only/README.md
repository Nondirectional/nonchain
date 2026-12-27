# 只引入模型接口的 Java 21 应用

这个独立应用从 [BOM](../../nonchain-bom/pom.xml) 获取版本，在自己的 [pom.xml](pom.xml) 里只声明 `nonchain-model`。它没有继承仓库的父 POM。[ModelOnly.java](src/main/java/io/github/nondirectional/nonchain/examples/ModelOnly.java) 提供一个离线向量模型，分别统计文本的 Unicode 码点数和数字个数。输入 `Java 21` 应得到 `[7, 2]`。这个模型只用来检查接入方式。

从仓库根目录使用 JDK 21 运行以下命令。首个命令检查 Maven 所用的 Java 版本，第二个命令构建 1.0 并在 `verify` 阶段运行应用。

```sh
mvn -version
mvn -f nonchain-parent/pom.xml clean verify
```

成功时能看到 `Model-only: 2 dimensions`。从仓库根目录运行 `mvn clean verify` 会检查同一组 1.0 模块和应用。两个入口都要求 JDK 21 或更高版本，编译目标为 Java 21。

## 在仓库外使用

本例使用 Nonchain 1.0.0。先在仓库根目录运行 `mvn -f nonchain-parent/pom.xml clean install` 将父 POM、BOM 和各库安装到本地 Maven 仓库。也可[使用校验过的分发包](../../docs/overview/release-1.0.md#直接使用分发包)，在下列 Maven 命令中加上 `-Dmaven.repo.local="$repo"`。将本目录的 `pom.xml` 和 `src/` 复制到任意空目录，在新目录下运行以下命令。

```sh
mvn clean verify
mvn dependency:tree -Dscope=runtime
```

应用只有一条仓库内依赖链，`model-only → nonchain-model → nonchain-core`。唯一的外部运行库是 `com.fasterxml.jackson.core:jackson-core`，用于读取[结构化输出](../../nonchain-model/README.md)。Maven Enforcer 会检查传递依赖，若引入 Agent、模型适配器或厂商 SDK，构建会在运行示例之前停止。BOM 只管理版本，不会把其他模块带到运行时。各模块的职责见[依赖图](../../docs/overview/module-boundaries-1.0.md#仓库内依赖图)。
