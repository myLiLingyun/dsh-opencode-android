# 升级 DSH / OpenCode 后重新打包

从 1.0.0 起分为两条独立发布线：

- **App**：`app/build.gradle` 的 `versionName`；不含运行时，约 8MB，无原生库。
- **运行时**：`scripts/build_runtime.py` 的 `RUNTIME_VERSION`；输出独立 `.tar.gz`，
  内含 proot、基础 rootfs、Node、DSH、opencode、OpenSSH。

兼容规则：运行时主版本必须与 App 相同，且运行时版本 ≤ App 版本。
例如 App 1.0.0 接受 1.0.0；未来的 App 1.1.0 接受 1.0.x/1.1.0，不接受 2.0.0。

## 1. 改版本号

编辑 `scripts/build_runtime.py`：

```python
BASE_VERSION    = "24.04.5"   # 一般不用动
NODE_VERSION    = "24.22.3"   # DSH 要求 node >= 24.9
DSH_VERSION     = "0.2.2-rc.5"
OPENCODE_VERSION= "2.4.3"
PNPM_VERSION    = "10.34.9"
RUNTIME_VERSION = "1.0.0"     # 独立运行时语义版本
```

opencode 不再从 npm 下载二进制，而是使用源码构建的 JS bundle：

```python
OPENCODE_NODE_BUNDLE = os.environ.get(
    "OPENCODE_NODE_BUNDLE", os.path.join(VENDOR, "opencode-node.tgz"))
OPENCODE_NODE_SHA256 = os.environ.get(
    "OPENCODE_NODE_SHA256", "<bundle 的 sha256>")
OPENCODE_SOURCE_SHA256 = "d91c6b94…e8c14"   # v2.4.3 源码 tar 的 sha256
```

版本对应的来源：

| 组件 | 来源 |
| --- | --- |
| Node | `https://cdn.npmmirror.com/binaries/node/v{NODE_VERSION}/node-v{NODE_VERSION}-linux-arm64.tar.xz` |
| opencode | 本地 `vendor/opencode-node.tgz`（源码构建，见下节）；构建时校验 sha256 |
| DSH | npm：`@deepseek-ai/dsh@{DSH_VERSION}`（走 `NPM_REGISTRY`，默认 npmmirror） |
| proot | Termux 仓库固定版本；打进运行时 `/opt/proot` |
| OpenSSH | `BASE_PACKAGES` 里的 `openssh-server/openssh-client/openssh-sftp-server` |

> 国内构建建议保持 `NPM_REGISTRY=https://registry.npmmirror.com` 和
> `BASE_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports`（默认值）。

### 1.1 构建 opencode Node bundle（v2.4.3）

运行时不再内置官方 arm64 ELF，而是内置 `packages/cli` 的 `build-node.ts --bundle-only`
产物（`opencode.mjs` + `assets/`），由运行时里的 Node 24 执行。当前 bundle 的 sha256
为 `d0c82991976d0a2343bf3974f9a538585b21fee20f386f05b2fb1744593df64b`。

```bash
# 源码 v2.4.3（sha256 d91c6b946249011ba86a93442daf0b4ffff7da2bb88d0260df265acc172e8c14）
curl -L -o opencode-2.4.3.tar.gz \
  https://gh-proxy.com/https://github.com/anomalyco/opencode/archive/refs/tags/v2.4.3.tar.gz
tar -xzf opencode-2.4.3.tar.gz
cd opencode-2.4.3
BUN_CONFIG_REGISTRY=https://registry.npmmirror.com bun install --os='*' --cpu='*'
cd packages/cli
OPENCODE_CHANNEL=latest OPENCODE_VERSION=2.4.3 OPENCODE_TARGET=linux-arm64 \
  bun run script/build-node.ts --bundle-only --skip-install
```

产物在 `packages/cli/dist-node/`。打成运行时使用的归档（顶层必须是
`opencode-node/`）：

```bash
cd /path/to/parent
mkdir -p opencode-node
cp -a opencode-2.4.3/packages/cli/dist-node/opencode.mjs opencode-node/
cp -a opencode-2.4.3/packages/cli/dist-node/assets opencode-node/
tar -czf bundle-l4.tar.gz opencode-node
cp bundle-l4.tar.gz /path/to/dsh-opencode-android/vendor/opencode-node.tgz
sha256sum /path/to/dsh-opencode-android/vendor/opencode-node.tgz
```

重新构建后 sha256 会变：把实际值写进 `OPENCODE_NODE_SHA256`，或构建时用
`OPENCODE_NODE_SHA256=<实际值> python3 scripts/build_runtime.py` 覆盖。

构建脚本会生成 `/opt/opencode/bin/opencode` 启动壳：

```sh
#!/bin/sh
exec /opt/node/bin/node --use-system-ca --disable-warning=ExperimentalWarning \
  /opt/opencode/lib/opencode-node/opencode.mjs "$@"
```

Node < 26 不传 `--experimental-ffi`（Node 24 不识别），因此 opencode TUI
（OpenTUI 依赖 `node:ffi`）无法启动；`serve` / Pair / Web UI 不受影响。
当 `NODE_VERSION` 升到 26.1+ 时脚本会自动加回该 flag。

## 2. 清缓存（可选）

下载产物按文件名缓存在 `vendor/`。Node / base rootfs / debs 版本号变了会自动重新下载；
opencode bundle 不会被下载，必须按上一节自行构建并放到 `vendor/opencode-node.tgz`。
`build/rootfs` 每次都会重建。

```bash
rm -rf build/rootfs dist
```

## 3. 重新生成运行时

```bash
python3 scripts/build_runtime.py
```

脚本依次：校验 `vendor/opencode-node.tgz` → 下载 base rootfs / Node / debs →
组装 rootfs（opencode 解包到 `/opt/opencode/lib/opencode-node` 并生成启动壳）→
安装补丁后的 proot 到 `/opt/proot` → 裁剪 → 生成 `manifest.json` → 压缩成
`dist/dsh-opencode-runtime-<RUNTIME_VERSION>-arm64.tar.gz`（+ `.sha256`）。

manifest 里的 `runtimeVersion` 决定 App 是否接受它；`buildId` 会显示在
App 的「运行时」页，用来确认设备上导入的是哪一版。
`schema` 为 4，`components` 是 `{组件: 版本}` 对象，App 运行时页按固定顺序
（node / dsh / opencode / ssh / pnpm）逐行显示，并在首行显示
`<distro>-<distroVersion>`。示例：

```json
{
  "schema": 4,
  "runtimeVersion": "1.0.0",
  "buildId": "…",
  "builtAt": "…",
  "rootfsBytes": 1042392277,
  "distro": "ubuntu",
  "distroVersion": "24.04.5",
  "components": {
    "node": "24.22.3",
    "dsh": "0.2.2-rc.5",
    "opencode": "2.4.3",
    "ssh": "9.6p1",
    "pnpm": "10.34.9"
  },
  "opencodeRuntime": "node",
  "opencodeBundleSha256": "d0c82991976d0a2343bf3974f9a538585b21fee20f386f05b2fb1744593df64b",
  "opencodeSourceSha256": "d91c6b946249011ba86a93442daf0b4ffff7da2bb88d0260df265acc172e8c14"
}
```

> schema 4 是对未发布 1.0.0 的破坏性调整：旧 schema 3 归档（components 为数组、
> 顶层带 node/dsh/… 字段）会被 App 拒绝并提示重新生成运行时，不再兼容。
> 归档默认用 gzip 级别 4 压缩，可用 `RUNTIME_COMPRESS_LEVEL=0..9` 覆盖；级别越高归档越小、构建越慢。
> 当前 1.0.0 运行时（rootfsBytes 约 1.04GB）4 级压缩约 286 MiB。

## 4. 构建 APK

APK 不含运行时、不含原生库，直接构建即可：

```bash
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk
gradle clean :app:assembleDebug
# 或 scripts/build_apk.sh
```

产物：`app/build/outputs/apk/debug/app-debug.apk`（约 8MB）。

> targetSdk 固定为 28：Android 10+ 只允许 targetSdk < 29 的应用从应用私有目录
> 执行文件，运行时里的 proot 依赖这一点（Termux 同款做法）。不要随手调高。

## 5. 导入运行时

1. 把 `.tar.gz` 传到手机；
2. 打开 App →「运行时」→「导入运行时…」，用系统文件选择器选中；
3. App 先读归档首个 `manifest.json` 校验版本，再解压到 `files/runtime`。
   导入会先停止全部服务并**清空开关**（不会自动重启），导入完成后需手动打开服务。

## 6. 升级后必须自测的点

1. 全新安装只显示「运行时 / 外观」；
2. 导入运行时成功，五个标签出现（运行时 / Agent / SSH / FTP / 外观）；
3. DSH 开关能出现带 `?token=` 的链接，浏览器能打开 UI；
4. opencode 开关能启动，Pair 能生成 `http://127.0.0.1:<port>/auth/connect/...`；
5. SSH 能启动，`ssh-keygen` 生成 host key，公钥登录成功；
6. FTP 能连接并上传/下载；
7. 断网（飞行模式）也能启动服务；
8. 终端里跑一次 `node -v`（v24.22.3）、`opencode --version`
   （`opencode2-node v2.4.3`）、`sshd -V`；
9. `node-pty` 可用（DSH 的 bash 工具能执行命令）；
10. 直接跑 `opencode`（TUI）应报 OpenTUI FFI 不可用；这是 Node 24 的已知限制，
    `serve` / Pair / Web UI 正常即可。

## 7. 常见升级问题

| 现象 | 处理 |
| --- | --- |
| DSH 启动报 native module 错误 | 确认 `npm install` 装了 `linux-arm64` 的 optional 包（`node-pty/prebuilds/linux-arm64`、`@img/sharp-linux-arm64`、`node-addon-system-linux-arm64`） |
| DSH 启动报 sandbox 错误 | 运行时已设置 `DSH_PERMISSION_MODE=danger-full-access`；若新版本改了 sandbox 机制，检查 `ProotRunner.java` 的环境变量 |
| opencode 新版改了 `serve --service` / `pair` 参数 | 改 `ProotRunner.opencodeServe()/opencodePair()`，并用 `opencode <cmd> --help` 核对；链接解析正则见 `RuntimeController.PAIR_LINK` |
| 构建报 `opencode node bundle not found` | 按 1.1 节构建并把归档放到 `vendor/opencode-node.tgz`，或设 `OPENCODE_NODE_BUNDLE=<路径>` |
| 构建报 sha256 mismatch | 重新构建后 hash 会变；用 `OPENCODE_NODE_SHA256=<实际值>` 覆盖，或更新脚本常量 |
| `opencode` 启动报 `bad option: --experimental-ffi` | 说明直接执行了 `.mjs`；统一走 `/opt/opencode/bin/opencode` 启动壳，Node <26 不要传该 flag |
| opencode TUI 报 `Failed to initialize OpenTUI render library` | Node 24 无 `node:ffi`，已知限制；serve / Pair / Web UI 不受影响。升到 Node ≥26.1 后脚本会自动加 `--experimental-ffi` |
| 同版本运行时无法重新导入 | App 只接受严格更新的版本；先「删除运行时」再导入，或提高 `RUNTIME_VERSION` |
| 新 App 读不到旧运行时 | 检查运行时主版本是否等于 App 的主版本、且不大于 App 版本 |
| SSH 无法启动 | 检查 rootfs 里 `/usr/sbin/sshd`、`ssh-keygen`、`sftp-server`，以及 `/etc/passwd` 的 `sshd` 用户 |
| 端口无法监听 | Android 应用不能绑定 <1024 端口；UI 已限制 1024–65535 |
| 新版 DSH 要求更高 Node | 调高 `NODE_VERSION`（npmmirror 有官方 linux-arm64 构建），同时确认 glibc/内核兼容 |
| 运行时导入后 proot 无法执行 | 确认 targetSdk 仍为 28；Android 10+ 的 W^X 只对 targetSdk<29 放行应用私有目录执行 |

## 8. 回滚

App 与运行时版本互不影响：改回旧 `RUNTIME_VERSION` 重新生成并导入，
或覆盖安装旧 APK。设备侧 `files/home` 里的会话、SSH 公钥、FTP 文件不会被清掉；
如运行时损坏，清除应用数据后重新导入。
