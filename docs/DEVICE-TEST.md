# 真机验收清单（明日）

前置：Android 7.0+ / arm64-v8a / 允许 USB 调试；电脑 `adb devices` 能看到设备。

## 运行时分离（1.0.0）

R0. 全新安装（无运行时）只显示「运行时 / 外观」；Agent / SSH / FTP 隐藏
R1. 运行时页「导入运行时…」选择 `dsh-opencode-runtime-1.0.0-arm64.tar.gz`，进度正常，完成后五个 tab 出现
R1a. 若设备已安装过旧的 1.0.0 运行时，先「删除运行时」再导入（App 只接受严格更新的版本）
R1b. 导入前已开启的服务在导入后开关应显示为关闭（服务不会自动重启）
R2. 用改过 `runtimeVersion`（如 1.1.0 或 2.0.0）的归档导入应被拒绝；
    旧 schema 3 归档（components 为数组）也应被拒绝，并提示重新生成运行时
R3. 「删除运行时」后服务停止、服务标签重新隐藏，files/home 数据保留
R4. 升级 App（不清数据）后已导入运行时仍可用

## 界面 / 主题（1.0.2）

0. 五个 tab：运行时 / Agent / SSH / FTP / 外观；标题右侧「查看日志」按钮
0a. Agent 标签同时显示 DSH、OpenCode 两张服务卡；DSH 区域不再显示运行时版本/build，
    也不再显示“服务运行在 APK 内置的 proot 容器中。”
0b. 外观页卡片标题为「Material Design 版本」；MD1 / MD2 / MD3 始终可选，
    Android 12–15 额外提供 MD You，Android 16+ 额外提供 MD3 Expressive；
    默认选中最高档；切换立即生效且重启保持
0b1. 选择 MD1 后界面正常重建，卡片/按钮/单选/滑块/对话框可用，无主题崩溃
0b2. 外观页「调色盘」有默认 + 8 套色板；切换后所有 MD 版本的主色/强调色与选中态可见，
    亮色/暗色下文字与背景对比度正常；选择「默认」时 MD You 仍为动态取色；重启保持
0b3. MD1/MD2/MD3 下 MD 版本单选圆圈、各页面开关都跟随调色盘主色（不再固定黑/蓝）；
    禁用状态仍有足够对比度
0b4. MD2 下 Tab 文案不再强制大写：Agent 显示为 Agent，不是 AGENT
0c. 亮色/暗色/跟随系统切换；UI 大小滑块 80%–130% 生效且重启保持
0d. 系统导航栏/状态栏颜色跟随主题，图标亮暗正确
0e. Android 14/15/16 上 targetSdk 28 的应用仍可安装；proot 能从 files/runtime/rootfs/opt/proot 执行

## 安装与首次启动

1. `adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. 启动 App，允许通知（Android 13+）
3. 首次只显示「运行时 / 外观」；在「运行时」导入
   `dist/dsh-opencode-runtime-1.0.0-arm64.tar.gz`
4. 等待导入/解压（约 1.2GB，建议 ≥2GB 可用空间），完成后出现全部服务标签
5. 运行时页应显示运行时 `1.0.0` + build id。

## 电池优化

5. 新装时首页应出现黄色“建议关闭电池优化”提示条
6. 点「去关闭」能进入系统授权页；授权返回后提示条消失
7. 不授权时服务仍可运行，但长时间息屏后可能被冻结

## Agent / DSH

8. 打开 DSH 开关 → 状态“启动中…” → 出现链接
9. 链接形如 `http://127.0.0.1:<port>/?token=...`，点「打开」用 Chrome 能进 UI
10. 在 Web UI 里让 agent 执行一次 bash（验证 node-pty / PTY）
11. 关闭开关 → 进程退出，链接消失

## Agent / opencode

12. 打开 opencode 开关 → 状态显示端口 URL
13. 点「Pair 一次」→ 确认框 → 出现
    `http://127.0.0.1:<port>/auth/connect/<code>` 链接
14. 浏览器打开该链接能进 opencode Web UI
15. 再 Pair 一次，旧链接在 5 分钟内也失效（一次性）
16. 关闭开关 → 服务停止
16a. SSH 终端里 `node -v` → `v24.22.3`；`opencode --version` → `opencode2-node v2.4.3`；
     `opencode` 直接启动 TUI 预期失败：
     `Failed to initialize OpenTUI render library: OpenTUI native FFI is not available...`
     （Node 24 无 `node:ffi`，记录症状即可，不算回归）

## SSH（1.0.0）

23. SSH tab：添加公钥（剪贴板只读一次，内容确认后填入，确认保存）；非法/重复被拒
24. 列表逐行显示，删除需二次确认
25. 启动 SSH，PC 上 `adb forward tcp:2222 tcp:2222` 后
    `ssh -p 2222 -i <key> root@127.0.0.1` 能登录，PTY 正常
26. 转发模式：关 → `ssh -L` 失败；自动 → 只放行 127.0.0.1:3080 / 127.0.0.1:4096，
    且 DSH / opencode 未运行时也写死这两个端口；切换关/自动立即重启 sshd
27. 手动模式：切换 AllowTcpForwarding / X11Forwarding / PermitOpen 后点「应用并重启」生效
27b. 手动模式修改设置时只显示手动字段和应用按钮；关/自动不显示手动字段

## FTP（1.0.0）

28. FTP tab 启动，FileZilla 用 `dsh` + 显示密码登录（被动模式）
29. 上传/下载/重命名/删除/建目录正常，根目录对应 `/root/ftp/`
30. `CWD ../../etc` 被拒绝
31. 绑定 0.0.0.0 后局域网客户端能连；端口/账号修改后重启生效

## 稳定性 / 边界

17. 飞行模式下重开两个服务（先停再开）：应仍能启动（离线）
18. 打开两个服务后息屏 10 分钟，重新点亮：链接仍能访问
19. `adb shell am force-stop io.github.mylilingyun.dshopencode` 后重进 App：
    所有服务开关应为关闭，服务不会被自动拉起；需要手动重新打开
20. 通知栏「停止全部」生效
21. 复制日志按钮输出可读，用于排错
22. 卸载重装：`files/home` 数据清空（预期）

## 排错命令

```bash
adb logcat -s DSHOC
adb shell run-as io.github.mylilingyun.dshopencode ls -l files/runtime
adb shell run-as io.github.mylilingyun.dshopencode cat files/runtime/manifest.json
adb forward tcp:<port> tcp:<port>   # 想在电脑浏览器里看时
```
