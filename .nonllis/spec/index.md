# Spec Index

> 指针，不是目标：这里只登记"写代码前该读什么、提交前该查什么"，规范正文在各文件里。
> 项目规范随任务进行用 nonllis-update-spec 逐次沉淀到本目录。

---

## Pre-Development Checklist

- 修改 1.0 模块或示例前阅读[Java 21 模块和依赖](nonchain-1.0.md)。
- 修改 Agent、Graph、State 或 Trace 前阅读[执行结果与状态快照](execution.md)。

---

## Quality Check

- 1.0 变更按[构建与消费验证](nonchain-1.0.md#构建与消费验证)核对 BOM、依赖方向与独立应用。
- 执行路径变更按[回归检查](execution.md#回归检查)核对成功、失败和边界行为。
