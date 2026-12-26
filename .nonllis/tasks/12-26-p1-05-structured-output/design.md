# 设计

`StructuredOutput.of(Person.class)` 从宿主指定的记录类型构建一次类型描述，既生成不可变 `JsonSchema`，又将合法的 JSON 值绑定到同一份字段列表。按声明顺序生成 `properties` 与 `required`，嵌套对象均设 `additionalProperties: false`。列表元素和数组元素递归使用同一规则。拒绝循环类型、原始集合、任意对象、动态属性和不可访问的构造器。

调用方可以直接使用 `ChatModel.generate(prompt, type)`，也可携带 `ModelRequest` 的设置。发送前检查实时取消、能力与显式 Schema 冲突，使用当前模型协议生成一次，先检查停止原因再解析正文。手动处理流时可把完整响应交给同一类型描述。

JSON 语法只使用 Jackson Core。严格读取单个值，禁止重复键。完整语法检查先于构造记录，解析异常屏蔽响应、位置上下文和底层异常。合法 JSON 的结构和取值问题通过 `OutputValidationException.path()` 标注，路径只使用已声明的字段和数组下标。对额外字段标出父对象，避免把任意模型内容放进诊断。记录构造器可进一步约束业务值。

Jackson 版本在 1.0 父 POM 统一。独立应用仅额外允许一个无厂商依赖的解析库，使用 Maven Enforcer 及外部安装验证传递依赖。按用户的持续授权自主决策，限本地实施、评审、提交和归档。
