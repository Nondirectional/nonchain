# 安装 Nonchain 1.0.0

使用 JDK 21 和 Maven 3.9。可以从本仓库安装到本地 Maven 仓库，也可以[校验并解压 1.0.0 分发包](release-1.0.md#直接使用分发包)。两种方式使用同一份 BOM。以下默认以源码安装为例。使用分发包时，每条应用构建命令都要加上 `-Dmaven.repo.local="$repo"`。

## 构建库

在仓库根目录执行下列命令。`mvn -version` 输出中的 Java 版本应为 21。终端的 `java` 和 IDE 里 Maven 使用的 JDK 可能不同。

```sh
java -version
mvn -version
mvn clean install
```

首次构建需要准备 Maven 插件和第三方依赖。缓存完整后可用 `mvn -o clean install`。安装内容为父 POM、BOM 和 11 个库。应用示例参与验证，跳过安装。只想运行测试时使用 `mvn clean verify`。本机验证使用内存数据、本地回环服务和合成输入，不需要真实模型账户。

## 在应用中导入 BOM

新建一个与源码仓库分开的目录，把以下内容保存为 `pom.xml`。示例选择 `nonchain-model`，不继承库的父 POM。

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId>
  <artifactId>hello-nonchain</artifactId>
  <version>1.0</version>
  <properties>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <maven.compiler.release>21</maven.compiler.release>
  </properties>
  <dependencyManagement>
    <dependencies>
      <dependency>
        <groupId>io.github.nondirectional</groupId>
        <artifactId>nonchain-bom</artifactId>
        <version>1.0.0</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
    </dependencies>
  </dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.github.nondirectional</groupId>
      <artifactId>nonchain-model</artifactId>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <artifactId>maven-compiler-plugin</artifactId>
        <version>3.15.0</version>
      </plugin>
    </plugins>
  </build>
</project>
```

按[快速开始](getting-started.md)创建 `src/main/java/Hello.java`。把模型接入真实服务时，在 `dependencies` 下按需加入 `nonchain-openai`。构建 Agent 再加 `nonchain-agent`。所有 Nonchain 库的版本由同一个 BOM 管理，无需在单个库上重复写版本。

## 检查类路径

在应用目录运行以下命令。

```sh
mvn dependency:tree -Dscope=runtime
```

本页示例的运行时树应只包含 `nonchain-model`、`nonchain-core` 和 `jackson-core`。安装全部库不会使它们自动成为应用依赖。另一个[纯模型示例](../../examples/model-only/README.md)还会用 Maven Enforcer 拒绝意外引入的 SDK 或 Agent。

| 现象 | 先检查 |
| --- | --- |
| JDK 版本被拒绝或不认识 `release 21` | 同时检查 `JAVA_HOME`、`mvn -version` 和 IDE 的 Maven 运行环境 |
| 提示找不到 BOM 或父 POM | 确认仓库根目录的 `install` 已成功，两边使用同一 Maven 本地仓库和版本 |
| 库依赖缺少版本 | BOM 应放在 `dependencyManagement` 中且使用 `pom` 和 `import` |
| 出现 `NoClassDefFoundError` | 检查[可选文档解析器](../document/readers.md)、驱动与运行时树，移除尚未改写的 0.x 扩展 |
| 旧的 `com.non.chain` 导入无法解析 | 按[升级指南](../migrations/upgrade-1.0.md)替换相应 API，再重新编译 |
