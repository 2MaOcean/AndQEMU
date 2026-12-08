#!/usr/bin/env bash
# ci/build-qemu.sh — 交叉编译 QEMU 11.1.4（x86_64/i386 softmmu + qemu-img）
# 用法: bash ci/build-qemu.sh <NDK 路径>
# 产物: app/jniLibs/arm64-v8a/libqemu_sys_x64.so / libqemu_sys_i386.so / libqemu_img.so
#       app/assets/pcbios.zip
set -euo pipefail
REPO=$(cd "$(dirname "$0")/.." && pwd)
NDK="${1:?用法: build-qemu.sh <NDK路径>}"
API=24
NB="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
TC="$NB/aarch64-linux-android$API-clang"
TCXX="$NB/aarch64-linux-android$API-clang++"
STAGE="$REPO/stage"
W="$REPO/ci/work"
QEMU_VER=11.1.4
JOBS=$(nproc)
mkdir -p "$W" "$REPO/app/jniLibs/arm64-v8a" "$REPO/app/assets"
export PATH="$NB:$PATH"

# ---------- 1. 源码 ----------
QDIR="$W/qemu-$QEMU_VER"
if [ ! -x "$QDIR/configure" ]; then
  rm -rf "$QDIR" "$W/qemu.tar.xz"     # 清掉残缺的旧包/旧目录
  f="$W/qemu.tar.xz"
  for u in "https://download.qemu.org/qemu-$QEMU_VER.tar.xz" \
           "https://mirrors.edge.kernel.org/pub/linux/utils/system/qemu/qemu-$QEMU_VER.tar.xz"; do
    echo "下载 $u"
    curl -fsSL --retry 3 --connect-timeout 20 -o "$f" "$u" && break
  done
  echo "包大小: $(stat -c%s "$f" 2>/dev/null || echo 0)"
  echo "2ec793f6eb71425797906837e05f7539df2ba580810d5bcfcbb06f2dc9b07458  $f" | sha256sum -c -   # termux 官方校验值
  tar -xJf "$f" -C "$W"
  rm -f "$f"
  [ -x "$QDIR/configure" ] || { echo "FATAL: 解包不完整（缺 configure）" >&2; exit 1; }
fi

# ---------- 2. termux 安卓补丁集 ----------
cd "$QDIR"
if [ ! -f .patched ]; then
  for p in "$REPO"/ci/patches/*.patch; do
    echo "应用 $(basename "$p")"
    patch -p1 < "$p"
  done
  touch .patched
fi

# ---------- 2.5 librt 垫片 ----------
# qemu meson 硬性 find_library('rt')（clock_gettime 等），bionic 全在 libc 里、无 librt
# 注意用子 shell —— 不能泄漏 cwd（否则后面 cd build 后 ../configure 找不到）
if [ ! -f "$STAGE/lib/librt.a" ]; then
  ( mkdir -p "$W/rt-stub" && cd "$W/rt-stub"
    echo "static int __andqemu_rt_stub;" > stub.c
    "$TC" -O2 -c stub.c -o stub.o
    "$NB/llvm-ar" rcs librt.a stub.o
    cp librt.a "$STAGE/lib/" )
fi

# ---------- 3. configure + ninja ----------
mkdir -p build && cd build
# QEMU 11 的 configure 已瘦身：binutils 工具改为环境变量解析（AR/NM/OBJCOPY/STRIP）
export AR="$NB/llvm-ar" NM="$NB/llvm-nm" OBJCOPY="$NB/llvm-objcopy" STRIP="$NB/llvm-strip"
export RANLIB="$NB/llvm-ranlib" LD="$TC" AS="$TC"
# cross file 会写 ${cross_prefix}pkg-config（NDK 无此名），用 PKG_CONFIG 环境变量覆盖
export PKG_CONFIG="$STAGE/bin/pkg-config"
if [ ! -f config-host.mak ]; then
  # 注意：configure 续行参数之间不能插注释行（反斜杠续行会把注释并进上一命令）
  # 注：不能加 -lcharset —— libiconv.a 已内含 localcharset.o，whole-archive 会撞重复符号
  # 注：--wrap-mode 不是 configure 用户选项；meson 依赖解析本就 pkg-config 优先
  PKG_CONFIG_LIBDIR="$STAGE/lib/pkgconfig:$STAGE/share/pkgconfig" \
  ../configure \
    --prefix="$PWD/install" \
    --cpu=aarch64 \
    --cross-prefix=aarch64-linux-android- \
    --host-cc=gcc \
    --cc="$TC" --cxx="$TCXX" --objcc="$TC" \
    --extra-cflags="-I$STAGE/include -O2" \
    --extra-ldflags="-L$STAGE/lib -Wl,--whole-archive -lglib-2.0 -lgobject-2.0 -lgio-2.0 -lgmodule-2.0 -lgthread-2.0 -lffi -lintl -lpcre2-8 -lpixman-1 -lslirp -liconv -lz -landroid-shmem -l:libandroid-setjmp.a -Wl,--no-whole-archive -lm -llog -Wl,-z,max-page-size=16384" \
    --target-list=x86_64-softmmu,i386-softmmu \
    --enable-vnc --disable-vnc-sasl --disable-vnc-jpeg \
    --enable-iconv --enable-virtfs --enable-slirp \
    --disable-docs --disable-guest-agent --disable-stack-protector \
    --disable-gnutls --disable-nettle --disable-gcrypt --disable-auth-pam \
    --disable-sdl --disable-gtk --disable-vte --disable-curses --disable-opengl \
    --disable-xen --disable-seccomp --disable-libusb --disable-usb-redir --disable-spice \
    --disable-libssh --disable-curl --disable-libnfs --disable-libiscsi --disable-rbd \
    --disable-bzip2 --disable-lzo --disable-snappy --disable-lzfse --disable-zstd \
    --disable-numa --disable-capstone --disable-fdt \
    --disable-vhost-user --disable-vhost-user-blk-server \
    --audio-drv-list= \
    --with-pkgversion=AndQEMU
    # 注：--wrap-mode 不是 configure 用户选项（内部才用）；meson 依赖解析本来就
    # 系统 pkg-config 优先，stage 里有 slirp.pc 即可保证用打补丁的系统 libslirp。
fi
grep -i "slirp" config-host.mak || true
ninja -j$JOBS qemu-system-x86_64 qemu-system-i386 qemu-img

# ---------- 4. 汇总 jniLibs（可执行改名 lib*.so，装到 nativeLibraryDir 即可 exec） ----------
JL="$REPO/app/jniLibs/arm64-v8a"
strip_to() { # strip_to <src> <dest>
  "$NB/llvm-strip" -o "$2" "$1"
  chmod 755 "$2"
  ls -la "$2"
}
strip_to qemu-system-x86_64 "$JL/libqemu_sys_x64.so"
strip_to qemu-system-i386   "$JL/libqemu_sys_i386.so"
strip_to qemu-img           "$JL/libqemu_img.so"

# ---------- 5. pc-bios → assets ----------
cd "$QDIR/pc-bios"
rm -f "$REPO/app/assets/pcbios.zip"
zip -qr "$REPO/app/assets/pcbios.zip" .
ls -la "$REPO/app/assets/pcbios.zip"
echo "== QEMU 构建完成 =="
