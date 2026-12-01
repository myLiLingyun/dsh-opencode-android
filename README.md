# DSH + OpenCode for Android

一个把 **DeepSeek Harness (DSH)** 和 **OpenCode** 跑在安卓上的启动器。
免 root、免 Termux：运行时是独立的 Linux arm64 离线包（proot 容器），
APK 本身不含运行时，由用户在「运行时」页导入。

> 当前版本：App **1.0.2**，运行时 **1.0.0**。自 1.0.0 起运行时与 App 分离：
> APK 约 8MB；运行时归档 `dsh-opencode-runtime-1.0.0-arm64.tar.gz` 单独发布/由脚本生成。

- Material 多标签：**运行时 / Agent / SSH / FTP / 外观**；Agent 标签内同时管理 DSH 与 OpenCode；
  标题栏右侧「查看日志」；未导入运行时时自动隐藏 Agent / SSH / FTP 标签
- Material Design 版本每次启动检测：MD1 / MD2 / MD3 / MD You / MD3 Expressive，默认最高档；
  亮色/暗色/跟随系统；UI 大小 80%–130% 缩放；系统状态栏/导航栏跟随主题
- 调色盘：默认 + 8 套可访问色板，统一覆盖所有 Material Design 版本（亮/暗各自校验对比度）
- 运行时管理：导入 `.tar.gz`、版本兼容校验、删除；App 与运行时版本分离
- DSH 启动后显示带 `?token=` 的本地链接，一键用浏览器打开
- opencode 启动后可生成 `opencode pair` 一次性登录链接（5 分钟、仅一次）
- proot 容器内 OpenSSH：公钥管理二级页、端口/绑定地址、端口转发关/自动/手动模式
- 应用内置 FTP 服务端：根目录 `/root/ftp/`，可配端口/绑定/账号
- 检测到未关闭电池优化时给出提示，可直接跳转授权
- 前台服务保活；进程崩溃自动重启；日志可复制

## 构建

环境要求（本仓库已验证）：Linux x86_64、Python 3.10+、Node/npm、JDK 25（或带 javac 的 JDK 17+）、
Android SDK（platform 36、build-tools 36）、arm64 真机（Android 7.0+，arm64-v8a）。

```bash
# 1. 安装 Android SDK 组件（一次）
yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-36" "build-tools;36.0.0"

# 2. 构建 APK（不含运行时，约 8MB）
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk
gradle clean :app:assembleDebug
# 或一键：scripts/build_apk.sh
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 3. 生成独立运行时归档（首次约 5 分钟）
python3 scripts/build_runtime.py
# 产物：dist/dsh-opencode-runtime-1.0.0-arm64.tar.gz + .sha256
```

`scripts/build_runtime.py` 会：
1. 下载 base rootfs、Node 24、Termux proot 及对应 arm64 .deb；
2. 组装 `build/rootfs`（Node + pnpm + DSH + opencode + 工具链），其中 opencode
   使用 `vendor/opencode-node.tgz`（v2.4.3 源码构建的 JS bundle，跑在 Node 24 上），
   脚本不会联网下载 opencode；
3. 把打过补丁的 proot 安装到 `rootfs/opt/proot`；
4. 生成 `dist/dsh-opencode-runtime-<版本>-arm64.tar.gz`（`manifest.json` + `rootfs/`）。

> 首次构建前需要准备 `vendor/opencode-node.tgz`：这是用 opencode v2.4.3 源码
> `build-node.ts --bundle-only` 构建出的 `opencode-node/{opencode.mjs,assets}` 归档。
> 构建配方见 [docs/UPGRADING.md](docs/UPGRADING.md)；脚本会校验固定 sha256。

版本都固定在 `scripts/build_runtime.py` 顶部。升级 DSH / opencode 见
[docs/UPGRADING.md](docs/UPGRADING.md)。

## 目录

| 路径 | 内容 |
| --- | --- |
| `app/` | Android 应用（Java + AndroidX/Material，无原生库、无运行时） |
| `scripts/build_runtime.py` | 离线运行时的下载、组装、proot 安装、打包 |
| `docs/UPGRADING.md` | DSH / opencode 升级后如何重新打包 |
| `docs/ARCHITECTURE.md` | 运行时结构、proot 参数、进程与链接协议 |
| `docs/DEVICE-TEST.md` | 真机验收清单 |

## SSH / FTP

- SSH 默认 `127.0.0.1:2222`，仅密钥登录（root），host key 首次启动生成。
  端口转发分「关 / 自动 / 手动」；**自动**固定放行 DSH（`127.0.0.1:3080`）和
  opencode（`127.0.0.1:4096`）端口，不检测服务是否运行；**手动**由 UI 选择
  `AllowTcpForwarding`、`X11Forwarding` 并填写 `PermitOpen`（每行 host:port）。
  切换「关 / 自动」会立即重启 sshd，切换时会提示「更改端口转发配置将立即重启sshd。」
- FTP 默认 `127.0.0.1:2121`，用户名 `dsh` + 首次随机密码，仅被动模式（PASV/EPSV）。
  根目录固定为 `/root/ftp/`（宿主 `files/home/ftp`），路径穿越会被 550 拒绝。
- 两者都需要在 App 里开启开关；SSH 需要运行时已解压。

## 已验证

- 0.1.0：本机 qemu 下 `node` / `node-pty` / DSH web（token 链接、HTTP 303）/
  `opencode serve` / `opencode pair` 通过，并已真机验证；
- 0.2.0：FTP 服务端协议在本机用 Python `ftplib` 跑通（上传/下载/MLSD/路径穿越拒绝）；
  sshd 配置通过 qemu `sshd -t` 语法检查；
- 1.0.0：运行时与 APK 分离，APK 约 8MB（无原生库），运行时归档约 286MB；
  opencode 改为 v2.4.3 源码构建的 Node bundle，qemu 下
  `opencode --version` / `serve --service` / Web UI 资源 / `pair` 均通过；
  TUI 因 Node 24 无 `node:ffi` 不可用（详见 `docs/ARCHITECTURE.md`）；
- 1.0.1：外观页新增 MD1（MaterialComponents Bridge 主题），卡片标题改为
  「Material Design 版本」；App 版本 1.0.1，仍接受运行时 1.0.0；
- 1.0.2：修复 MD1 主色对比度过低；外观页新增调色盘（默认 + 8 套可访问色板），
  统一作用于 MD1/MD2/MD3/MD You/MD3 Expressive；单选圆圈、开关与 Tab 选中色
  显式跟随调色盘；修复 MD2 下 Tab 文案被强制大写（Agent 不再显示为 AGENT）；
  服务开关改为仅进程内有效，不再跨进程恢复；
- `minSdk 24`（Android 7.0+），`targetSdk 28`（Termux 同款：允许从应用私有目录执行 proot）；
- 真机验收清单见 [docs/DEVICE-TEST.md](docs/DEVICE-TEST.md)。

## 说明

- 应用自身只监听本机地址，不主动联网；DSH / opencode 子进程及终端可以正常联网。
- 运行时归档约 286MB，导入后解压约 1.2GB 到应用私有目录，需要约 2GB 可用空间；
  运行时页支持重复导入（升级）和删除，`files/home` 数据始终保留。
- opencode 用源码构建的 JS bundle 运行在 Node 24 上：`serve` / Pair / Web UI 正常，
  但 TUI（OpenTUI）需要 Node ≥26.1 的 `node:ffi`，当前不可用；终端里仍可执行
  `opencode --version` / `opencode pair` 等服务命令。
- 导入运行时不会自动启动服务：会先停止全部服务并清空开关，导入成功后再手动打开。
  之后升级 APK 只替换运行时，`/root`（会话、配置、workspace）保留在 `files/home`。
- 服务开关（DSH / OpenCode / SSH / FTP）不持久化：App 进程被结束或服务重启后
  全部回到关闭状态，不会自动拉起服务；端口、公钥、主题等设置仍会保存。
- 只支持 arm64-v8a、Android 7.0 (API 24) 及以上。minSdk 不能再低：运行时里的
  Termux proot 官方构建最低要求 API 24（ELF / Android 24），Node 官方 linux-arm64
  构建也以现代内核为基线。APK 的 targetSdk 28 是为了让 Android 10+ 允许从应用
  私有目录执行运行时里的 proot（Termux 的 W^X 兼容做法）。
- 侧载应用，未上架应用商店。

## 许可证

- 代码（`app/`、`scripts/`）：**GPL-3.0-or-later**，全文见 [LICENSE](LICENSE)，
  版权与 “or later” 声明见 [COPYRIGHT](COPYRIGHT)。
- 文档（`README.md`、`docs/`、`THIRD_PARTY_NOTICES.md`）：**GPL-3.0-or-later
  或 CC BY-NC-SA 4.0** 双许可，详见 [docs/LICENSE.md](docs/LICENSE.md)。
- 第三方组件遵循各自的上游许可，见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
