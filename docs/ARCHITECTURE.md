# 运行时结构

```
MainActivity / RuntimeService (前台服务)
        │
        ▼
RuntimeController（单例，单线程 worker）
        │ 从 SAF 导入 dsh-opencode-runtime-<ver>-arm64.tar.gz
        │ 先校验 manifest.json 版本，再解压到 files/runtime/{manifest.json,rootfs}
        │ proot 也在 rootfs/opt/proot，targetSdk 28 允许从应用私有目录执行
        │ 持久化开关：SharedPreferences("runtime")
        ▼
ProotRunner  →  files/runtime/rootfs/opt/proot/bin/proot（应用私有目录）
        │         targetSdk 28 允许从 filesDir 执行
        │         PROOT_LOADER / LD_LIBRARY_PATH / PROOT_L2S_DIR 指向 /opt/proot
        ▼
Linux arm64 rootfs（proot 容器，glibc）
        ├─ /opt/node           Node 24（官方 linux-arm64）
        ├─ /opt/pnpm           pnpm 10
        ├─ /opt/dsh            @deepseek-ai/dsh 生产依赖
        ├─ /opt/opencode       opencode 2.4.3（源码构建 Node bundle）
        │    ├─ bin/opencode   启动壳（exec Node 24）
        │    └─ lib/opencode-node/{opencode.mjs,assets}
        ├─ /opt/node/bin, /opt/pnpm/bin … 在 PATH 里
        ├─ /root  ← 绑定到 app files/home（会话、配置、workspace 持久化）
        └─ /tmp   ← 绑定到 app files/tmp
```

## 启动命令

DSH：

```
proot --kill-on-exit --link2symlink -0 -r rootfs -b … -b home:/root -w /root/workspace \
  /usr/bin/env -i HOME=/root DSH_PERMISSION_MODE=danger-full-access … \
  /opt/node/bin/node /opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js web --no-open --host 127.0.0.1 --port 3080
```

DSH 会在 stdout 打印 `dsh web: http://127.0.0.1:<port>/?token=...`，
`RuntimeController.DSH_LINK` 解析后展示。

opencode：

```
/opt/opencode/bin/opencode serve --service --hostname 127.0.0.1 --port 4096
```

`bin/opencode` 只是启动壳，实际执行：

```
/opt/node/bin/node --use-system-ca --disable-warning=ExperimentalWarning \
  /opt/opencode/lib/opencode-node/opencode.mjs serve --service --hostname 127.0.0.1 --port 4096
```

bundle 自带的 shebang 含 `--experimental-ffi`（Node 26.1+ 才有），Node 24 会直接
报 `bad option`，所以启动壳显式调用 node 并省略该 flag；`NODE_VERSION` 升到 26+
时构建脚本会自动加回。

`--service` 让它以“共享后台服务”的身份注册到
`/root/.local/state/opencode/service.json`；端口固定为 4096。
之后 Pair 按钮新起一个 proot 执行：

```
/opt/opencode/bin/opencode pair
```

从输出解析 `http://127.0.0.1:<port>/auth/connect/<code>`（一次性、5 分钟）。
`RuntimeController.PAIR_LINK` 是解析正则。

## 为什么用 proot 容器

- DSH 依赖 glibc、node-pty、bwrap/landlock 等 Linux 语义，Android bionic 下需要
  大量重编译；proot 容器直接用官方 Node / 源码构建的 opencode bundle / npm prebuild。
- proot 二进制来自 Termux 官方 aarch64 构建，装在运行时的 `/opt/proot`
  （`bin/proot`、`loader`、`lib/libtalloc.so`、`lib/libandroidshmem.so`）。
  APK 的 targetSdk 固定为 28：Android 10+ 的 W^X 只放行 targetSdk<29 的应用
  从私有目录执行文件（Termux 同款做法）。**没有编译任何东西**，只改了两个
  `DT_NEEDED` 名字以匹配文件名。

## 数据与升级

- `files/home` → `/root`：DSH 会话/配置、opencode 配置、workspace 都在这里。
- `files/runtime/{manifest.json,rootfs}`：可替换的运行时；启动时读 manifest
  校验主版本与版本上限。导入/删除只动这里，`files/home` 保留。
- 升级 APK 不会改运行时；升级运行时时旧树会被替换，服务开关会被清空，
  导入后需手动重新打开。

## SSH 与 FTP

- SSH 使用 proot 容器内的 OpenSSH sshd（`/usr/sbin/sshd -D -e -f /root/.ssh/dshoc_sshd_config`），
  host key 与配置都在 `files/home/.ssh`，`authorized_keys` 由二级页管理。
  自动模式固定生成 `AllowTcpForwarding local` + `PermitOpen 127.0.0.1:3080
  127.0.0.1:4096`，不检测服务是否运行；手动模式直接写用户选择的
  `AllowTcpForwarding` / `X11Forwarding` / `PermitOpen`。切换关/自动会立即重启 sshd。
- FTP 是 App 进程内的 Java 服务端（不经过 proot），根目录 `files/home/ftp` 即 guest 的
  `/root/ftp`；仅被动模式，路径经 canonical 校验限制在根目录内。

## 运行时分离与兼容

- APK 不含 base rootfs/Node/DSH/opencode，也不含原生库或 proot；全部在运行时归档里。
  targetSdk 固定 28，这是 Android 10+ 允许从应用私有目录执行 `/opt/proot` 的条件。
- 运行时归档结构：`manifest.json`（第一个条目）+ `rootfs/`；运行时版本独立为
  `RUNTIME_VERSION`（如 1.0.0）。`manifest.json` 的 `schema` 为 4，
  `components` 是 `{组件: 版本}` 对象（node / dsh / opencode / ssh / pnpm），
  `distro` / `distroVersion` 单独记录发行版；App 在运行时页先显示
  `<distro>-<distroVersion>`，再按固定顺序逐行显示组件。schema 3 旧归档
  （components 数组）会被拒绝，需用当前脚本重新生成。
- 兼容规则：运行时主版本 == App 主版本，且运行时版本 ≤ App 版本。
  App 1.0.1 接受 1.0.0；不兼容时隐藏服务标签并提示重新导入。
- 未安装运行时时只显示「运行时 / 外观」两个标签。

## 已知取舍

- 默认 `DSH_PERMISSION_MODE=danger-full-access`：Android 内核下 bwrap/landlock
  不可用，DSH 默认的 `workspace-write` 会 fail-closed；proot 本身即隔离边界。
- 已裁掉 `libreoffice-kit-wasm`（约 146MB，office 转换引擎），其余 DSH 功能保留；
  需要时可在 guest 里重新 `npm install @deepseek-ai/libreoffice-kit-wasm`。
- opencode 用源码构建的 JS bundle（约 77MB，替代 257MB 官方二进制）跑在 Node 24 上。
  `serve` / Pair / Web UI 正常；TUI（OpenTUI）依赖 `node:ffi`（Node ≥26.1 +
  `--experimental-ffi`），当前会以
  `Failed to initialize OpenTUI render library` 退出，属于已知取舍。
- DNS：每次启动把 Android 当前 DNS 写入 rootfs 的 `/etc/resolv.conf`，
  取不到时退回 `223.5.5.5 / 1.1.1.1`。
- 只监听 127.0.0.1，不做远程访问；同一台手机的浏览器可直接打开。
