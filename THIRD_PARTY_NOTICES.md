# 第三方组件声明

本项目自有代码（`app/`、`scripts/`）按 GPL-3.0-or-later 许可，见根目录 `LICENSE`；
文档按 GPL-3.0-or-later 或 CC BY-NC-SA 4.0 双许可，见 `docs/LICENSE.md`。
下列第三方组件仍遵循各自的上游许可。

APK 本身只含 AndroidX / Material（Apache-2.0）与自有代码，不含运行时。
下列运行时组件随 `dsh-opencode-runtime-*.tar.gz` 单独分发；proot 仅重命名
`DT_NEEDED` 字符串以便放进 rootfs（未改变逻辑）：

| 组件 | 版本 | 许可 | 来源 |
| --- | --- | --- | --- |
| Ubuntu 24.04 base (arm64) | 24.04.5 | 各软件包各自许可 | https://cdimage.ubuntu.com/ubuntu-base/ |
| Node.js (linux-arm64) | 24.22.3 | MIT | https://nodejs.org/ |
| pnpm | 10.34.9 | MIT | https://github.com/pnpm/pnpm |
| DeepSeek Harness (`@deepseek-ai/dsh`) | 0.2.2-rc.5 | MIT | https://github.com/deepseek-ai/deepseek-harness |
| OpenCode（源码构建 Node bundle，运行在 Node 24） | 2.4.3 | MIT | https://github.com/anomalyco/opencode tag v2.4.3（源码 sha256 `d91c6b94…e8c14`） |
| proot（Termux 构建，随运行时） | 5.1.107.102 | GPL-2.0 | https://github.com/termux/proot |
| OpenSSH (openssh-server/client/sftp-server) | 9.6p1 | BSD | https://www.openssh.com/ |
| AndroidX AppCompat / RecyclerView | 1.8.0 / 1.4.0 | Apache-2.0 | https://developer.android.com/jetpack |
| Material Components for Android | 1.14.0 | Apache-2.0 | https://github.com/material-components/material-components-android |
| libtalloc | 2.5.0 | LGPL-3.0-or-later | https://www.samba.org/ftp/talloc/ |
| libandroid-shmem | 0.7 | MIT | https://github.com/termux/libandroid-shmem |
| Ubuntu 工具包（git/curl/ripgrep 等） | 见 rootfs | 各自许可 | 见 rootfs 内 `/usr/share/doc` 与 packages |

proot 的 GPL-2.0 源码可从上述 Termux 仓库获取；本 APK 未修改其源码。
完整的 Ubuntu 软件包清单可通过 rootfs 内的 `dpkg -l` 查看（`dpkg` 未裁剪时）。

OpenCode bundle（`/opt/opencode/lib/opencode-node`）内还包含其 npm 依赖的预编译
原生/wasm 资源，如 `@lydell/node-pty-linux-arm64`、`@yuuang/ffi-rs-linux-arm64-gnu`、
`@opentui/core-linux-arm64`、`web-tree-sitter`、`@silvia-odwyer/photon-node`、
`@parcel/watcher-linux-arm64-glibc`、`@ff-labs/fff-bin-linux-arm64-gnu` 与
`opencode-pty`；它们各自遵循上游许可，许可文本随 assets 一并保留。Node 24 下
`node:ffi` 不可用，因此 OpenTUI/TUI 不启用。
