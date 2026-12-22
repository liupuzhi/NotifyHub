# NotifyHub · 发送消息说明与审阅工作台 (`message-send`)

- **实例标识**：`message-send`
- **承载方式**：`notify-console` 开发专用页面（路由 `/dev/workbench/message-send`，仅 `import.meta.env.DEV` 开发态挂载，生产构建自动排除）
- **访问权限与只读保障**：复用宿主 JWT 鉴权；所有数据读取均走只读接口或脱敏快照，绝不触发消息发送、群发撤回、熔断演练或对账写库。

## 启动与打开方式

```bash
cd notify-console
npm run dev
```

1. **后端运行中（`notify-core:8080` 已启动）**：登录 `notify-console` 后，点击左侧栏「开发审阅 → 发送消息工作台」，或在「发送流水」抽屉点击「在工作台审阅」直达对应 `messageId`。可自由切换「本地实测快照」与「实时只读」模式。
2. **后端未启动（纯离线探索与审阅）**：直接访问 `http://localhost:5173/dev/workbench/message-send`（或在连接错误页点击「打开发送消息工作台（离线快照态）」），即可完整探索 5 条业务线静态机制、分支推演与本地脱敏实测快照。

## 刷新本地脱敏快照（纯只读）

```bash
cd notify-console
npm run workbench:snapshot:message-send
```

仅执行只读 `SELECT` 与日志文件扫描，所有手机号、邮箱与验证码均自动脱敏后写入 `src/workbench/message-send/data/localSnapshot.json`。

## 一键卸载

```bash
cd notify-console
npm run workbench:uninstall -- message-send
```

- 仅移除 `message-send` 实例专有目录、快照脚本与宿主开发态注册块。
- 若你人工编辑过实例内文件，卸载脚本会保留已修改文件并报告冲突，绝不粗暴覆盖共享文件或清理业务数据。
- 重复执行安全幂等（零变更退出）。
