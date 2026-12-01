#!/usr/bin/env python3
"""Build the standalone offline Linux arm64 runtime archive.

Steps:
  1. download base rootfs / Node / proot / distro .debs
  2. assemble build/rootfs with DSH + opencode + Node + pnpm + tools;
     opencode is the source-built JS bundle from vendor/opencode-node.tgz
  3. install the patched proot launcher inside the rootfs
  4. produce dist/dsh-opencode-runtime-<ver>-arm64.tar.gz + manifest.json

Everything is prebuilt (no cross compilation); the only mutation is renaming
two DT_NEEDED entries of proot so the libraries can live next to it.
"""
import gzip
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.request
import urllib.error

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VENDOR = os.path.join(ROOT, "vendor")
BUILD = os.path.join(ROOT, "build")
ROOTFS = os.path.join(BUILD, "rootfs")
DIST = os.path.join(ROOT, "dist")


BASE_VERSION = "24.04.5"
BASE_URL = ("https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/"
              f"releases/24.04/release/ubuntu-base-{BASE_VERSION}-base-arm64.tar.gz")
NODE_VERSION = "24.22.3"
NODE_URL = f"https://cdn.npmmirror.com/binaries/node/v{NODE_VERSION}/node-v{NODE_VERSION}-linux-arm64.tar.xz"
OPENCODE_VERSION = "2.4.3"
OPENCODE_NODE_BUNDLE = os.environ.get(
    "OPENCODE_NODE_BUNDLE", os.path.join(VENDOR, "opencode-node.tgz"))
OPENCODE_NODE_SHA256 = os.environ.get(
    "OPENCODE_NODE_SHA256",
    "d0c82991976d0a2343bf3974f9a538585b21fee20f386f05b2fb1744593df64b")
OPENCODE_SOURCE_SHA256 = "d91c6b946249011ba86a93442daf0b4ffff7da2bb88d0260df265acc172e8c14"
OPENCODE_LIB = "opt/opencode/lib/opencode-node"
DSH_VERSION = os.environ.get("DSH_VERSION", "0.2.2-rc.5")
RUNTIME_VERSION = os.environ.get("RUNTIME_VERSION", "1.0.0")
MANIFEST_SCHEMA = 4
try:
    COMPRESS_LEVEL = int(os.environ.get("RUNTIME_COMPRESS_LEVEL", "4"))
except ValueError:
    COMPRESS_LEVEL = 4
COMPRESS_LEVEL = max(0, min(9, COMPRESS_LEVEL))
PNPM_VERSION = "10.34.9"
NPM_REGISTRY = os.environ.get("NPM_REGISTRY", "https://registry.npmmirror.com")
TERMUX_POOL = "https://packages.termux.dev/apt/termux-main/pool/main"
PROOT_DEBS = {
    "proot": f"{TERMUX_POOL}/p/proot/proot_5.1.107.102_aarch64.deb",
    "libtalloc": f"{TERMUX_POOL}/libt/libtalloc/libtalloc_2.5.0_aarch64.deb",
    "libandroid-shmem": f"{TERMUX_POOL}/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
}
BASE_MIRROR = os.environ.get("BASE_MIRROR", "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports")
BASE_PACKAGES = [
    "libstdc++6", "libgcc-s1", "git", "curl", "ripgrep", "less", "procps",
    "xz-utils", "unzip", "ca-certificates", "openssl",
    "openssh-server", "openssh-client", "openssh-sftp-server",
]

LOG = lambda *a: print("[build]", *a, flush=True)


def fetch(url, dest, label=None):
    label = label or os.path.basename(dest)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    if os.path.exists(dest) and os.path.getsize(dest) > 0:
        LOG(f"cached {label} ({os.path.getsize(dest)} bytes)")
        return dest
    LOG(f"downloading {label} <- {url}")
    tmp = dest + ".part"
    req = urllib.request.Request(url, headers={"User-Agent": "dsh-opencode-android/0.1"})
    with urllib.request.urlopen(req, timeout=120) as r, open(tmp, "wb") as f:
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        last = 0
        while True:
            chunk = r.read(1 << 20)
            if not chunk:
                break
            f.write(chunk)
            done += len(chunk)
            if done - last > (16 << 20):
                last = done
                pct = f"{done * 100 // total}%" if total else "?"
                LOG(f"  {label}: {done >> 20} MiB / {total >> 20} MiB ({pct})")
    os.replace(tmp, dest)
    return dest


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def extract_tar(path, dest, strip=0, opener=None):
    os.makedirs(dest, exist_ok=True)
    if opener is None:
        opener = tarfile.open
    with opener(path, "r:*") as tf:
        members = []
        for m in tf.getmembers():
            parts = m.name.split("/")
            if strip:
                if len(parts) <= strip:
                    continue
                m.name = "/".join(parts[strip:])
            if not m.name:
                continue
            members.append(m)
        tf.extractall(dest, members=members, filter="fully_trusted")


def deb_data_member(deb_path):
    """Yield (name, bytes) members of the .deb data.tar.* archive."""
    with open(deb_path, "rb") as f:
        magic = f.read(8)
        if magic != b"!<arch>\n":
            raise RuntimeError(f"not a deb: {deb_path}")
        while True:
            hdr = f.read(60)
            if len(hdr) < 60:
                break
            name = hdr[0:16].decode().strip().rstrip("/")
            size = int(hdr[48:58].decode().strip())
            data = f.read(size)
            if size % 2:
                f.read(1)
            if name.startswith("data.tar"):
                return data
    raise RuntimeError(f"no data.tar in {deb_path}")


def extract_deb(deb_path, dest):
    data = deb_data_member(deb_path)
    with tarfile.open(fileobj=io.BytesIO(data)) as tf:
        tf.extractall(dest, filter="fully_trusted")


# ---------------------------------------------------------------- apt resolve
def load_packages():
    pkgs = {}
    for comp in ("main", "universe"):
        url = f"{BASE_MIRROR}/dists/noble/{comp}/binary-arm64/Packages.gz"
        dest = os.path.join(VENDOR, "base", f"Packages-{comp}.gz")
        fetch(url, dest, f"base Packages ({comp})")
        with gzip.open(dest, "rt", errors="replace") as f:
            stanza = {}
            for line in f:
                line = line.rstrip("\n")
                if not line:
                    if stanza.get("Package"):
                        pkgs.setdefault(stanza["Package"], []).append(stanza)
                    stanza = {}
                    continue
                if line[0] in " \t":
                    continue
                if ":" in line:
                    k, v = line.split(":", 1)
                    stanza[k] = v.strip()
            if stanza.get("Package"):
                pkgs.setdefault(stanza["Package"], []).append(stanza)
    return pkgs


def pick(pkgs, name):
    cands = [p for p in pkgs.get(name, [])
             if p.get("Architecture") in ("arm64", "all")]
    if not cands:
        return None
    cands.sort(key=lambda p: p.get("Version", ""))
    return cands[-1]


def dep_names(dep_text):
    for clause in dep_text.split(","):
        clause = clause.strip()
        if not clause:
            continue
        yield [alt.strip() for alt in clause.split("|")]


def resolve_base(pkgs, wanted):
    chosen = {}
    queue = list(wanted)
    while queue:
        name = queue.pop(0)
        if name in chosen:
            continue
        p = pick(pkgs, name)
        if p is None:
            LOG(f"  ! package not found: {name}")
            continue
        chosen[name] = p
        for field in ("Pre-Depends", "Depends"):
            for alts in dep_names(p.get(field, "")):
                resolved = None
                for alt in alts:
                    base = alt.split("(")[0].split(":")[0].strip()
                    if not base or base.startswith("$"):
                        continue
                    if pick(pkgs, base) is not None:
                        resolved = base
                        break
                if resolved and resolved not in chosen:
                    queue.append(resolved)
    return chosen


def download_base_debs(pkgs, wanted):
    chosen = resolve_base(pkgs, wanted)
    out = []
    os.makedirs(os.path.join(VENDOR, "debs"), exist_ok=True)
    for name, p in sorted(chosen.items()):
        fn = os.path.basename(p["Filename"])
        dest = os.path.join(VENDOR, "debs", fn)
        if not (os.path.exists(dest) and os.path.getsize(dest) > 0):
            fetch(f"{BASE_MIRROR}/{p['Filename']}", dest, f"deb {name}")
        out.append(dest)
    LOG(f"base packages: {len(out)} debs")
    return out


# ------------------------------------------------------------------ assembly
def run(cmd, cwd=None, env=None, check=True):
    LOG("$ " + " ".join(cmd))
    e = dict(os.environ)
    if env:
        e.update(env)
    p = subprocess.run(cmd, cwd=cwd, env=e)
    if check and p.returncode != 0:
        raise RuntimeError(f"command failed ({p.returncode}): {cmd}")
    return p


def npm_install(prefix, args, env_extra=None):
    e = {
        "npm_config_registry": NPM_REGISTRY,
        "npm_config_fund": "false",
        "npm_config_audit": "false",
        "npm_config_update_notifier": "false",
        "npm_config_ignore_scripts": "true",
        "npm_config_os": "linux",
        "npm_config_cpu": "arm64",
        "npm_config_libc": "glibc",
    }
    if env_extra:
        e.update(env_extra)
    run(["npm", "install", "--prefix", prefix, "--omit=dev",
         "--ignore-scripts", "--no-fund", "--no-audit"] + args, env=e)


# --------------------------------------------------------------- opencode node
def node_major():
    return int(NODE_VERSION.split(".")[0])


def opencode_wrapper():
    """Shell launcher for the JS entrypoint.

    The bundle's own shebang adds --experimental-ffi, which Node 24 rejects.
    Launch it through node explicitly instead; once NODE_VERSION moves to 26+
    the flag is added back so the TUI can use node:ffi.
    """
    ffi = " --experimental-ffi" if node_major() >= 26 else ""
    return ("#!/bin/sh\n"
            "exec /opt/node/bin/node --use-system-ca"
            f"{ffi} --disable-warning=ExperimentalWarning "
            f"/{OPENCODE_LIB}/opencode.mjs \"$@\"\n")


def verify_opencode_bundle():
    path = OPENCODE_NODE_BUNDLE
    if not os.path.isfile(path):
        raise RuntimeError(
            f"opencode node bundle not found: {path}\n"
            "Build it from the official v2.4.3 source and copy it to that path "
            "(or set OPENCODE_NODE_BUNDLE=/path/to/bundle.tar.gz). "
            "See docs/UPGRADING.md for the build recipe.")
    size = os.path.getsize(path)
    if size < (30 << 20):
        raise RuntimeError(f"opencode node bundle looks truncated: {path} ({size} bytes)")
    digest = sha256(path)
    if OPENCODE_NODE_SHA256 and digest != OPENCODE_NODE_SHA256:
        raise RuntimeError(
            f"opencode node bundle sha256 mismatch: actual {digest} != "
            f"expected {OPENCODE_NODE_SHA256}\n"
            "When using a rebuilt bundle, set OPENCODE_NODE_SHA256=<actual> "
            "or update the constant in scripts/build_runtime.py.")
    LOG(f"opencode node bundle: {path} ({size >> 20} MiB, sha256={digest[:16]}...)")
    return digest


def install_opencode_node():
    """Install the source-built JS bundle plus a shell launcher."""
    dest = os.path.join(ROOTFS, OPENCODE_LIB)
    if os.path.exists(dest):
        shutil.rmtree(dest)
    os.makedirs(dest)
    LOG(f"installing opencode node bundle into /{OPENCODE_LIB}")
    extract_tar(OPENCODE_NODE_BUNDLE, dest, strip=1)
    entry = os.path.join(dest, "opencode.mjs")
    archive = os.path.join(dest, "assets", "app-archive.bin")
    if not os.path.isfile(entry) or os.path.getsize(entry) < (20 << 20):
        raise RuntimeError("opencode bundle layout unexpected: opencode.mjs missing or small")
    if not os.path.isfile(archive) or os.path.getsize(archive) < (20 << 20):
        raise RuntimeError(
            "opencode bundle layout unexpected: assets/app-archive.bin missing or small")
    pty = os.path.join(dest, "assets", "opencode-pty", "opencode-pty")
    if not os.path.isfile(pty):
        raise RuntimeError("opencode bundle missing assets/opencode-pty/opencode-pty")
    os.chmod(entry, 0o644)
    os.chmod(pty, 0o755)
    wrapper = os.path.join(ROOTFS, "opt/opencode/bin/opencode")
    os.makedirs(os.path.dirname(wrapper), exist_ok=True)
    with open(wrapper, "w") as f:
        f.write(opencode_wrapper())
    os.chmod(wrapper, 0o755)
    LOG(f"opencode node runtime ready: node {NODE_VERSION}, ffi "
        f"{'on' if node_major() >= 26 else 'off'}")


def build_rootfs(debs):
    LOG("assembling rootfs")
    if os.path.exists(ROOTFS):
        shutil.rmtree(ROOTFS)
    os.makedirs(ROOTFS)
    extract_tar(os.path.join(VENDOR, "base-rootfs.tar.gz"), ROOTFS)
    for deb in debs:
        extract_deb(deb, ROOTFS)
    for d in ("opt", "opt/node", "opt/dsh", "opt/pnpm", "opt/opencode/bin",
              "opt/etc", "root", "root/workspace", "usr/local/bin", "tmp"):
        os.makedirs(os.path.join(ROOTFS, d), exist_ok=True)

    # Node
    extract_tar(os.path.join(VENDOR, f"node-v{NODE_VERSION}-linux-arm64.tar.xz"),
                os.path.join(ROOTFS, "opt", "node"), strip=1)
    for name, target in (("node", "/opt/node/bin/node"),
                         ("npm", "/opt/node/bin/npm"),
                         ("npx", "/opt/node/bin/npx"),
                         ("corepack", "/opt/node/bin/corepack")):
        link = os.path.join(ROOTFS, "usr/local/bin", name)
        if os.path.lexists(link):
            os.unlink(link)
        os.symlink(target, link)

    # pnpm
    npm_install(os.path.join(ROOTFS, "opt", "pnpm"), [f"pnpm@{PNPM_VERSION}"])
    pnpm_real = os.path.join(ROOTFS, "opt/pnpm/node_modules/pnpm/bin/pnpm.cjs")
    if not os.path.exists(pnpm_real):
        raise RuntimeError("pnpm install failed")
    os.makedirs(os.path.join(ROOTFS, "opt/pnpm/bin"), exist_ok=True)
    pnpm_link = os.path.join(ROOTFS, "opt/pnpm/bin/pnpm")
    if os.path.lexists(pnpm_link):
        os.unlink(pnpm_link)
    os.symlink("../node_modules/pnpm/bin/pnpm.cjs", pnpm_link)
    os.chmod(pnpm_real, 0o755)

    # DSH
    LOG(f"installing @deepseek-ai/dsh@{DSH_VERSION}")
    npm_install(os.path.join(ROOTFS, "opt", "dsh"),
                [f"@deepseek-ai/dsh@{DSH_VERSION}"])
    dsh_bin = os.path.join(ROOTFS, "opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js")
    if not os.path.exists(dsh_bin):
        raise RuntimeError("dsh install failed")

    # opencode (source-built JS bundle, runs on the bundled Node)
    install_opencode_node()
    for name, target in (("opencode", "/opt/opencode/bin/opencode"),):
        link = os.path.join(ROOTFS, "usr/local/bin", name)
        if os.path.lexists(link):
            os.unlink(link)
        os.symlink(target, link)

    # ripgrep: DSH imports @vscode/ripgrep and spawns <pkg>/bin/rg
    rg = os.path.join(ROOTFS, "usr/bin/rg")
    if not os.path.exists(rg):
        raise RuntimeError("base rootfs ripgrep missing")
    for base in ("opt/dsh/node_modules/@vscode/ripgrep",):
        d = os.path.join(ROOTFS, base, "bin")
        os.makedirs(d, exist_ok=True)
        shutil.copy2(rg, os.path.join(d, "rg"))
        os.chmod(os.path.join(d, "rg"), 0o755)

    # CA bundle from the ca-certificates package payload
    bundle = []
    share = os.path.join(ROOTFS, "usr/share/ca-certificates")
    for dirpath, _dirs, files in os.walk(share):
        for name in sorted(files):
            if name.endswith(".crt"):
                p = os.path.join(dirpath, name)
                try:
                    with open(p, "rb") as f:
                        bundle.append(f.read())
                except OSError:
                    pass
    certs = os.path.join(ROOTFS, "etc/ssl/certs")
    os.makedirs(certs, exist_ok=True)
    with open(os.path.join(certs, "ca-certificates.crt"), "wb") as f:
        f.write(b"\n".join(bundle))
    LOG(f"ca bundle: {len(bundle)} certs")

    # runtime config
    with open(os.path.join(ROOTFS, "etc/resolv.conf"), "w") as f:
        f.write("nameserver 223.5.5.5\nnameserver 1.1.1.1\n")
    with open(os.path.join(ROOTFS, "etc/hosts"), "w") as f:
        f.write("127.0.0.1 localhost\n::1 localhost\n")
    with open(os.path.join(ROOTFS, "root/.profile"), "w") as f:
        f.write('export PATH=/opt/node/bin:/opt/pnpm/bin:/opt/opencode/bin:$PATH\n'
                'export LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/lib/aarch64-linux-gnu\n'
                'export SSL_CERT_FILE=/etc/ssl/certs/ca-certificates.crt\n'
                'export CURL_CA_BUNDLE=/etc/ssl/certs/ca-certificates.crt\n'
                'export GIT_SSL_CAINFO=/etc/ssl/certs/ca-certificates.crt\n'
                'export DSH_PERMISSION_MODE=danger-full-access\n')
    # OpenSSH privilege-separation user: package postinst never runs here.
    passwd = os.path.join(ROOTFS, "etc/passwd")
    with open(passwd, "r", encoding="utf-8", errors="replace") as f:
        passwd_lines = f.read().splitlines()
    if not any(line.startswith("sshd:") for line in passwd_lines):
        used = set()
        for line in passwd_lines:
            parts = line.split(":")
            if len(parts) > 2 and parts[2].isdigit():
                used.add(int(parts[2]))
        uid = 105
        while uid in used:
            uid += 1
        passwd_lines.append(f"sshd:x:{uid}:65534::/run/sshd:/usr/sbin/nologin")
        with open(passwd, "w", encoding="utf-8") as f:
            f.write("\n".join(passwd_lines) + "\n")
    group = os.path.join(ROOTFS, "etc/group")
    with open(group, "r", encoding="utf-8", errors="replace") as f:
        group_lines = f.read().splitlines()
    if not any(line.startswith("sshd:") for line in group_lines):
        group_lines.append("sshd:x:65534:")
        with open(group, "w", encoding="utf-8") as f:
            f.write("\n".join(group_lines) + "\n")
    for d, mode in (("root/ftp", 0o755), ("root/.ssh", 0o700), ("run", 0o755)):
        path = os.path.join(ROOTFS, d)
        os.makedirs(path, exist_ok=True)
        os.chmod(path, mode)
    os.makedirs(os.path.join(ROOTFS, "etc/apt/sources.list.d"), exist_ok=True)
    with open(os.path.join(ROOTFS, "etc/apt/sources.list.d/ubuntu.sources"), "w") as f:
        f.write("Types: deb\n"
                "URIs: https://mirrors.tuna.tsinghua.edu.cn/ubuntu\n"
                "Suites: noble noble-updates noble-security\n"
                "Components: main universe restricted multiverse\n"
                "Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg\n")

    install_proot(ROOTFS)
    prune()
    return ROOTFS


def prune():
    LOG("pruning")
    # heaviest optional pieces: office conversion engine and build-only trees
    for rel in ("opt/dsh/node_modules/@deepseek-ai/libreoffice-kit-wasm",):
        target = os.path.join(ROOTFS, rel)
        if os.path.exists(target):
            shutil.rmtree(target, ignore_errors=True)
            LOG(f"removed {rel}")
    for rel in ("opt/node/include", "opt/node/share/doc", "opt/node/share/man",
                "usr/share/doc", "usr/share/man", "usr/share/info",
                "usr/lib/aarch64-linux-gnu/perl", "usr/lib/aarch64-linux-gnu/perl-base",
                "usr/share/perl", "usr/share/perl5", "usr/lib/perl"):
        target = os.path.join(ROOTFS, rel)
        if os.path.exists(target):
            if os.path.isdir(target):
                shutil.rmtree(target, ignore_errors=True)
            else:
                os.unlink(target)
    for name in os.listdir(os.path.join(ROOTFS, "usr/bin")):
        if name.startswith("perl"):
            try:
                os.unlink(os.path.join(ROOTFS, "usr/bin", name))
            except OSError:
                pass
    # TypeScript declarations are never read by the runtime
    # `lib/types` contains runtime JS (not only .d.ts): never remove it.
    removed = 0
    for dirpath, _dirs, files in os.walk(os.path.join(ROOTFS, "opt/dsh/node_modules")):
        for f in files:
            if f.endswith(".d.ts") or f.endswith(".d.ts.map"):
                try:
                    os.unlink(os.path.join(dirpath, f))
                    removed += 1
                except OSError:
                    pass
    LOG(f"removed {removed} TypeScript declaration files (lib/types JS kept)")
    maps = 0
    for dirpath, _dirs, files in os.walk(ROOTFS):
        for name in files:
            if name.endswith(".map"):
                os.unlink(os.path.join(dirpath, name))
                maps += 1
    LOG(f"removed {maps} source maps")
    # Only prune genuinely platform-specific prebuilds. Never match generic
    # words like "windows"/"darwin" in package names: @deepseek-ai packages such
    # as dsh-sandbox-windows-acl are imported on every platform.
    removed = 0
    dsh_modules = os.path.join(ROOTFS, "opt/dsh/node_modules")
    if os.path.isdir(dsh_modules):
        for dirpath, dirs, _files in os.walk(dsh_modules):
            if os.path.basename(dirpath) == "prebuilds":
                for d in list(dirs):
                    if d != "linux-arm64":
                        shutil.rmtree(os.path.join(dirpath, d), ignore_errors=True)
                        dirs.remove(d)
                        removed += 1
        img = os.path.join(dsh_modules, "@img")
        if os.path.isdir(img):
            for d in os.listdir(img):
                if d not in ("sharp-linux-arm64", "sharp-libvips-linux-arm64"):
                    shutil.rmtree(os.path.join(img, d), ignore_errors=True)
                    removed += 1
    for name in os.listdir(dsh_modules) if os.path.isdir(dsh_modules) else []:
        if name in ("sherpa-onnx-linux-x64", "node-addon-require-builtin-linux-x64-gnu",
                    "koffi-linux-x64", "sherpa-onnx-linux-x64-gnu"):
            shutil.rmtree(os.path.join(dsh_modules, name), ignore_errors=True)
            removed += 1
    LOG(f"removed {removed} foreign platform prebuild dirs")


def distro_id(rootfs):
    """Read the distro ID from the assembled rootfs; name the component after it."""
    try:
        with open(os.path.join(rootfs, "etc/os-release"), "r",
                  encoding="utf-8", errors="replace") as f:
            for line in f:
                if line.startswith("ID="):
                    value = line.split("=", 1)[1].strip().strip('"').strip("'")
                    if value:
                        return value.lower()
    except OSError:
        pass
    return "linux"


def make_tar():
    LOG(f"creating runtime archive {RUNTIME_VERSION}")
    os.makedirs(DIST, exist_ok=True)
    os.makedirs(BUILD, exist_ok=True)
    rootfs_bytes = dir_size(ROOTFS)
    distro = distro_id(ROOTFS)
    components = {
        "node": NODE_VERSION,
        "dsh": DSH_VERSION,
        "opencode": OPENCODE_VERSION,
        "ssh": "9.6p1",
        "pnpm": PNPM_VERSION,
    }
    built_at = time.strftime("%Y-%m-%dT%H:%M:%S%z")
    component_key = "+".join(f"{k}={v}" for k, v in components.items())
    build_id = hashlib.sha256(
        (RUNTIME_VERSION + built_at + component_key).encode()).hexdigest()[:12]
    manifest = {
        "schema": MANIFEST_SCHEMA,
        "runtimeVersion": RUNTIME_VERSION,
        "buildId": build_id,
        "builtAt": built_at,
        "rootfsBytes": rootfs_bytes,
        "distro": distro,
        "distroVersion": BASE_VERSION,
        "components": components,
        "opencodeRuntime": "node",
        "opencodeBundleSha256": sha256(OPENCODE_NODE_BUNDLE),
        "opencodeSourceSha256": OPENCODE_SOURCE_SHA256,
    }
    manifest_path = os.path.join(BUILD, "manifest.json")
    with open(manifest_path, "w") as f:
        json.dump(manifest, f, indent=2)

    archive_name = f"dsh-opencode-runtime-{RUNTIME_VERSION}-arm64.tar.gz"
    archive = os.path.join(DIST, archive_name)
    if os.path.exists(archive):
        os.unlink(archive)
    LOG(f"compressing rootfs with gzip -{COMPRESS_LEVEL}")
    with tarfile.open(archive, "w:gz", compresslevel=COMPRESS_LEVEL) as tf:
        tf.add(manifest_path, arcname="manifest.json")
        tf.add(ROOTFS, arcname="rootfs")
    size = os.path.getsize(archive)
    digest = sha256(archive)
    LOG(f"runtime archive: {archive} ({size >> 20} MiB, sha256={digest[:16]}...)")
    # Keep a copy for inspection / release notes.
    with open(os.path.join(DIST, archive_name + ".sha256"), "w") as f:
        f.write(digest + "  " + archive_name + "\n")
    return manifest



def dir_size(path):
    total = 0
    for dirpath, _dirs, files in os.walk(path):
        for name in files:
            p = os.path.join(dirpath, name)
            try:
                total += os.lstat(p).st_size
            except OSError:
                pass
    return total


# ----------------------------------------------------------------- proot/jni
def patch_needed(path, replacements):
    data = bytearray(open(path, "rb").read())
    if data[:4] != b"\x7fELF" or data[4] != 2:
        raise RuntimeError(f"not a 64-bit ELF: {path}")
    e_phoff = int.from_bytes(data[0x20:0x28], "little")
    e_phentsize = int.from_bytes(data[0x36:0x38], "little")
    e_phnum = int.from_bytes(data[0x38:0x3A], "little")
    e_shoff = int.from_bytes(data[0x28:0x30], "little")
    e_shentsize = int.from_bytes(data[0x3A:0x3C], "little")
    e_shnum = int.from_bytes(data[0x3C:0x3E], "little")

    segs = []
    for i in range(e_phnum):
        p = e_phoff + i * e_phentsize
        if int.from_bytes(data[p:p + 4], "little") != 1:
            continue
        p_offset = int.from_bytes(data[p + 8:p + 16], "little")
        p_vaddr = int.from_bytes(data[p + 16:p + 24], "little")
        p_filesz = int.from_bytes(data[p + 32:p + 40], "little")
        segs.append((p_vaddr, p_vaddr + p_filesz, p_offset))

    def vaddr_to_off(vaddr):
        for start_, end_, foff in segs:
            if start_ <= vaddr < end_:
                return foff + (vaddr - start_)
        raise RuntimeError(f"bad vaddr 0x{vaddr:x} in {path}")

    dyn = None
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        if int.from_bytes(data[off + 4:off + 8], "little") == 6:  # SHT_DYNAMIC
            doff = int.from_bytes(data[off + 0x18:off + 0x20], "little")
            dsize = int.from_bytes(data[off + 0x20:off + 0x28], "little")
            dyn = (doff, dsize)
            break
    if dyn is None:
        raise RuntimeError(f"no dynamic section: {path}")

    neededs, strtab_vaddr = [], None
    off, size = dyn
    for p in range(off, off + size, 16):
        tag = int.from_bytes(data[p:p + 8], "little", signed=True)
        val = int.from_bytes(data[p + 8:p + 16], "little")
        if tag == 0:
            break
        if tag == 1:
            neededs.append(val)
        elif tag == 5:
            strtab_vaddr = val
    if strtab_vaddr is None:
        raise RuntimeError(f"no strtab: {path}")
    strtab_off = vaddr_to_off(strtab_vaddr)

    changed = 0
    for index in neededs:
        pos = strtab_off + index
        nul = data.index(0, pos)
        old = data[pos:nul].decode("ascii")
        if old not in replacements:
            continue
        new = replacements[old]
        if len(new) > len(old):
            raise RuntimeError("replacement must not be longer")
        data[pos:pos + len(old)] = new.encode() + b"\x00" * (len(old) - len(new))
        changed += 1
    if changed == 0:
        raise RuntimeError(f"no DT_NEEDED replaced in {path}")
    with open(path, "wb") as f:
        f.write(data)
    LOG(f"patched {os.path.basename(path)}: {changed} needed entries")

def install_proot(rootfs):
    """Install the patched Termux proot launcher inside the runtime tree.

    targetSdk 28 lets Android execute this from the app data directory, so the
    APK no longer needs any native libraries (and carries no GPL binary).
    """
    LOG("installing proot into runtime")
    proot_dir = os.path.join(BUILD, "proot")
    if os.path.exists(proot_dir):
        shutil.rmtree(proot_dir)
    os.makedirs(proot_dir)
    for name, deb in PROOT_DEBS.items():
        path = os.path.join(VENDOR, "proot", f"{name}.deb")
        fetch(deb, path, f"{name}.deb")
        extract_deb(path, proot_dir)
    usr = os.path.join(proot_dir, "data/data/com.termux/files/usr")
    proot_bin = os.path.join(usr, "bin/proot")
    loader = os.path.join(usr, "libexec/proot/loader")
    talloc = os.path.join(usr, "lib/libtalloc.so.2.5.0")
    shm = os.path.join(usr, "lib/libandroid-shmem.so")
    for p in (proot_bin, loader, talloc, shm):
        if not os.path.exists(p):
            raise RuntimeError(f"missing proot component: {p}")
    patch_needed(proot_bin, {
        "libtalloc.so.2": "libtalloc.so",
        "libandroid-shmem.so": "libandroidshmem.so",
    })
    dest = os.path.join(rootfs, "opt", "proot")
    os.makedirs(os.path.join(dest, "bin"), exist_ok=True)
    os.makedirs(os.path.join(dest, "lib"), exist_ok=True)
    shutil.copy2(proot_bin, os.path.join(dest, "bin", "proot"))
    shutil.copy2(loader, os.path.join(dest, "loader"))
    shutil.copy2(talloc, os.path.join(dest, "lib", "libtalloc.so"))
    shutil.copy2(shm, os.path.join(dest, "lib", "libandroidshmem.so"))
    os.chmod(os.path.join(dest, "bin", "proot"), 0o755)
    os.chmod(os.path.join(dest, "loader"), 0o755)
    os.chmod(os.path.join(dest, "lib", "libtalloc.so"), 0o644)
    os.chmod(os.path.join(dest, "lib", "libandroidshmem.so"), 0o644)
    LOG("proot installed in runtime at /opt/proot")

def main():
    os.makedirs(VENDOR, exist_ok=True)
    verify_opencode_bundle()
    fetch(BASE_URL, os.path.join(VENDOR, "base-rootfs.tar.gz"), "base-rootfs")
    fetch(NODE_URL, os.path.join(VENDOR, f"node-v{NODE_VERSION}-linux-arm64.tar.xz"), "node")
    pkgs = load_packages()
    debs = download_base_debs(pkgs, BASE_PACKAGES)
    build_rootfs(debs)
    manifest = make_tar()
    LOG("done: " + json.dumps({k: manifest[k] for k in
        ("runtimeVersion", "buildId", "rootfsBytes")}, indent=2))


if __name__ == "__main__":
    main()
