#!/usr/bin/env bash
# ci/build-deps.sh — 交叉编译 QEMU 的全部依赖到 stage/（静态库）
# 用法: bash ci/build-deps.sh <NDK 路径>
# 产物: stage/{include,lib,share,bin} + stage/bin/pkg-config 包装器
set -euo pipefail
REPO=$(cd "$(dirname "$0")/.." && pwd)
NDK="${1:?用法: build-deps.sh <NDK路径>}"
API=24
NB="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
TC="$NB/aarch64-linux-android$API-clang"
TCXX="$NB/aarch64-linux-android$API-clang++"
STAGE="$REPO/stage"
W="$REPO/ci/work"
CROSS="$W/cross-aarch64.ini"
JOBS=$(nproc)
mkdir -p "$STAGE/include/sys" "$STAGE/lib/pkgconfig" "$STAGE/share/pkgconfig" "$STAGE/bin" "$W"
export PATH="$NB:$PATH"

log() { echo; echo "======== $* ========"; }

# pkg-config 包装器：只看 stage 的 .pc
cat > "$STAGE/bin/pkg-config" <<EOF
#!/bin/sh
export PKG_CONFIG_LIBDIR="$STAGE/lib/pkgconfig:$STAGE/share/pkgconfig"
exec /usr/bin/pkg-config "\$@"
EOF
chmod +x "$STAGE/bin/pkg-config"

# 生成交叉文件
sed -e "s|@NDKBIN@|$NB|g" -e "s|@STAGE@|$STAGE|g" "$REPO/ci/cross-aarch64.ini" > "$CROSS"

fetch() { # fetch <dest> <url> [备选url...]
  local dest="$1"; shift
  [ -s "$dest" ] && return 0
  local u
  for u in "$@"; do
    echo "下载 $u"
    if curl -fsSL --retry 3 --connect-timeout 20 -o "$dest" "$u"; then return 0; fi
  done
  echo "FATAL: 下载失败 $dest" >&2; return 1
}

get_tar() { # get_tar <规范目录名> <url> [备选...] → 解压到 $W/<规范目录名>
  local name="$1"; shift
  local d="$W/$name"
  [ -d "$d" ] && { echo "复用 $name"; return 0; }
  local f="$W/dl.tar.bin" top
  fetch "$f" "$@"
  echo "  包大小: $(stat -c%s "$f" 2>/dev/null || echo '?') 字节"
  # 注意：不能用 head -1（SIGPIPE 会令 tar 以 exit 2 死掉，配合 pipefail 杀死整个脚本）
  top=$(tar -tf "$f" 2>/dev/null | sed -n '1p' | cut -d/ -f1) || true
  tar -xf "$f" -C "$W"
  rm -f "$f"
  if [ "$top" != "$name" ] && [ -d "$W/$top" ]; then mv "$W/$top" "$d"; fi
  [ -d "$d" ] || { echo "FATAL: 解压失败 $name" >&2; return 1; }
}

mopt() { # mopt <srcdir> <k=v>... — 只保留目标工程 meson 真正存在的选项（提示走 stderr，防止污染命令替换）
  local src="$1"; shift
  local of="$src/meson_options.txt"
  [ -f "$of" ] || of="$src/meson.options"
  local out="" kv n
  for kv in "$@"; do
    n="${kv%%=*}"
    # 兼容两种声明风格：单行 option('name',... 与多行 option(\n  'name',
    if [ -f "$of" ] && grep -qE "(option\('$n')|(^[[:space:]]*'$n',)" "$of"; then
      out="$out -D$kv"
    else
      echo "  (跳过不存在选项: $n)" >&2
    fi
  done
  echo "$out"
}

meson_build() { # meson_build <srcdir> <builddir> <extra args...>
  local src="$1" bd="$2"; shift 2
  if [ ! -f "$bd/build.ninja" ]; then
    meson setup "$bd" "$src" --cross-file "$CROSS" -Dprefix="$STAGE" -Ddefault_library=static "$@"
  fi
  ninja -C "$bd"
  ninja -C "$bd" install
}

# ---------- 1. zlib ----------
log "1/10 zlib"
get_tar zlib https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.gz \
           https://zlib.net/fossils/zlib-1.3.1.tar.gz
( cd "$W/zlib" && [ -f libz.a ] || {
  CC="$TC" AR="$NB/llvm-ar" RANLIB="$NB/llvm-ranlib" STRIP="$NB/llvm-strip" \
    ./configure --static --prefix="$STAGE"
  make -j$JOBS && make install
} )
# zlib 不自带 .pc，而 glib 通过 pkg-config 找 zlib —— 手工补写
if [ ! -f "$STAGE/lib/pkgconfig/zlib.pc" ]; then
cat > "$STAGE/lib/pkgconfig/zlib.pc" <<EOF
prefix=$STAGE
libdir=\${prefix}/lib
includedir=\${prefix}/include
Name: zlib
Description: zlib compression library
Version: 1.3.1
Libs: -L\${libdir} -lz
Cflags: -I\${includedir}
EOF
fi

# ---------- 2. libiconv ----------
log "2/10 libiconv"
get_tar libiconv https://mirrors.kernel.org/gnu/libiconv/libiconv-1.17.tar.gz \
                 https://ftp.gnu.org/pub/gnu/libiconv/libiconv-1.17.tar.gz
( cd "$W/libiconv" && [ -f "$STAGE/lib/libiconv.a" ] || {
  CC="$TC" CXX="$TCXX" AR="$NB/llvm-ar" RANLIB="$NB/llvm-ranlib" STRIP="$NB/llvm-strip" \
    ./configure --host=aarch64-linux-android --prefix="$STAGE" \
      --enable-static --disable-shared --disable-nls
  make -j$JOBS && make install
} )

# ---------- 3. libandroid-support（termux 垫片：locale/multibyte） ----------
log "3/10 libandroid-support"
get_tar libandroid-support https://github.com/termux/libandroid-support/archive/refs/tags/v29.tar.gz
get_tar wcwidth https://github.com/termux/wcwidth/archive/refs/tags/v4.tar.gz
( cd "$W/libandroid-support" && [ -f "$STAGE/lib/libandroid-support.a" ] || {
  # wcwidth.c 在单独仓库（archive 里子模块为空）
  [ -f src/wcwidth.c ] || cp "$W/wcwidth/wcwidth.c" src/
  mkdir -p objects
  # 源码在 src/musl-ctype/ 与 src/musl-multibyte/ 子目录，需递归 find
  find src -type f -name '*.c' | while read -r c; do
    o="objects/$(echo "$c" | sed 's|^src/||;s|/|_|g;s|\.c$||').o"
    "$TC" -std=c99 -O2 -fPIC -Isrc -Isrc/musl-multibyte -Isrc/musl-ctype -c "$c" -o "$o"
  done
  "$NB/llvm-ar" rcu libandroid-support.a objects/*.o
  cp libandroid-support.a "$STAGE/lib/"
} )

# ---------- 4. libffi ----------
log "4/10 libffi"
get_tar libffi https://github.com/libffi/libffi/releases/download/v3.4.6/libffi-3.4.6.tar.gz
( cd "$W/libffi" && [ -f "$STAGE/lib/libffi.a" ] || {
  CC="$TC" CXX="$TCXX" AR="$NB/llvm-ar" RANLIB="$NB/llvm-ranlib" STRIP="$NB/llvm-strip" \
    ./configure --host=aarch64-linux-android --prefix="$STAGE" \
      --enable-static --disable-shared --disable-multi-os-directory
  make -j$JOBS && make install
} )

# ---------- 5. pcre2 ----------
log "5/10 pcre2"
get_tar pcre2 https://github.com/PCRE2Project/pcre2/releases/download/pcre2-10.44/pcre2-10.44.tar.bz2 \
              https://github.com/PCRE2Project/pcre2/releases/download/pcre2-10.45/pcre2-10.45.tar.bz2
( cd "$W/pcre2" && [ -f "$STAGE/lib/libpcre2-8.a" ] || {
  CC="$TC" CXX="$TCXX" AR="$NB/llvm-ar" RANLIB="$NB/llvm-ranlib" STRIP="$NB/llvm-strip" \
    ./configure --host=aarch64-linux-android --prefix="$STAGE" \
      --enable-jit --disable-shared --enable-static
  make -j$JOBS && make install
} )

# ---------- 6. pixman ----------
log "6/10 pixman"
get_tar pixman https://www.x.org/releases/individual/lib/pixman-0.44.2.tar.gz \
               https://gitlab.freedesktop.org/pixman/pixman/-/archive/pixman-0.44.2/pixman-pixman-0.44.2.tar.gz
meson_build "$W/pixman" "$W/pixman-build" \
  $(mopt "$W/pixman" tests=disabled demos=disabled gtk=disabled libpng=disabled)

# ---------- 6b. libintl 垫片（bionic 无 gettext） ----------
log "6b/10 libintl shim"
if [ ! -f "$STAGE/lib/libintl.a" ]; then
  mkdir -p "$W/intl-shim" && cd "$W/intl-shim"
  cp "$REPO"/ci/shim/libintl.h "$REPO"/ci/shim/libintl.c .
  "$TC" -O2 -fPIC -c libintl.c -o libintl.o
  "$NB/llvm-ar" rcs libintl.a libintl.o
  cp libintl.a "$STAGE/lib/"
  cp libintl.h "$STAGE/include/"
fi

# ---------- 7. glib（先 host 出工具，再交叉编译） ----------
log "7/10 glib 2.90.2"
get_tar glib https://download.gnome.org/sources/glib/2.90/glib-2.90.2.tar.xz
GLIBOPTS=$(mopt "$W/glib" tests=false introspection=disabled documentation=false \
  man-pages=disabled libmount=disabled selinux=disabled installed_tests=false glib_debug=disabled nls=disabled)
echo "glib 选项:$GLIBOPTS"
# 7a. host（提供 glib-compile-resources / gdbus-codegen 等构建工具）
if [ ! -x "$W/stage-host/bin/glib-compile-resources" ]; then
  ( cd "$W" && meson setup glib-host glib --prefix="$W/stage-host" -Ddefault_library=static $GLIBOPTS \
    && ninja -C glib-host && ninja -C glib-host install )
fi
export PATH="$W/stage-host/bin:$PATH"
# 7b. 安卓补丁（termux 全套）+ 前缀替换
( cd "$W/glib"
  if [ ! -f .patched ]; then
    for p in "$REPO"/ci/glib-patches/*.patch; do
      # 防御：跳过无效文件（如上游删除后误存的 404 JSON）
      if head -c 1 "$p" | grep -q '{'; then
        echo "跳过无效补丁 $(basename "$p")"
        continue
      fi
      echo "应用 glib 补丁 $(basename "$p")"
      patch -p1 < "$p"
    done
    grep -rl '@TERMUX_PREFIX@' . 2>/dev/null | while read -r f; do
      sed -i 's|@TERMUX_PREFIX@|/data/local/tmp/andqemu|g' "$f"
    done || true
    # gettext：bionic 无 libintl.h。方案 = proxy-libintl 式垫片（ci/shim，真头文件 + no-op 静态库），
    # 保留 ENABLE_NLS=1 默认值（glibintl.h enabled 分支只有声明无宏，与垫片头不冲突）。
    # termux 补丁把 libintl_deps 置空 → 改回 find_library('intl')，让 glib 自身链接垫片。
    sed -i 's/libintl_deps = \[\]/libintl_deps = cc.find_library('"'"'intl'"'"', required: false)/' meson.build
    touch .patched
  fi )
meson_build "$W/glib" "$W/glib-build" $GLIBOPTS

# ---------- 8. libslirp ----------
log "8/10 libslirp"
get_tar libslirp https://gitlab.freedesktop.org/slirp/libslirp/-/archive/v4.9.7/libslirp-v4.9.7.tar.gz
( cd "$W/libslirp" && python3 "$REPO/ci/patch-slirp.py" src/slirp.c )
meson_build "$W/libslirp" "$W/libslirp-build"

# ---------- 9. android-shmem ----------
log "9/10 android-shmem"
get_tar android-shmem https://github.com/termux/libandroid-shmem/archive/refs/tags/v0.7.tar.gz
( cd "$W/android-shmem" && [ -f "$STAGE/lib/libandroid-shmem.a" ] || {
  # 原版 shmem.c 缺 fcntl.h（open/O_RDWR），且 NDK 原版 paths.h 无 _PATH_TMP
  # （termux 是靠自家魔改 sysroot 才编过的）
  sed -i 's|#include <paths.h>|#include <fcntl.h>\n#include <paths.h>\n#ifndef _PATH_TMP\n#define _PATH_TMP "/data/local/tmp/"\n#endif|' shmem.c
  make libandroid-shmem.a CC="$TC" AR="$NB/llvm-ar" CFLAGS="-fpic -std=c11 -O2 -Wall"
  cp libandroid-shmem.a "$STAGE/lib/"
  mkdir -p "$STAGE/include/sys"
  cp shm.h "$STAGE/include/sys/shm.h"
} )

# ---------- 10. setjmp（qemu 协程修复，termux 方案） ----------
log "10/10 setjmp-aarch64"
( cd "$W" && [ -f "$STAGE/lib/libandroid-setjmp.a" ] || {
  mkdir -p setjmp-build/private
  cp "$REPO"/ci/setjmp/setjmp.S setjmp-build/
  # 文件名 private-xxx.h 必须映射为 private/xxx.h（setjmp.S 用 <private/xxx.h> 引用）
  for h in "$REPO"/ci/setjmp/private-*.h; do
    b=$(basename "$h")
    cp "$h" "setjmp-build/private/${b#private-}"
  done
  cd setjmp-build
  "$TC" -c setjmp.S -I. -o setjmp.o
  "$NB/llvm-ar" rcs libandroid-setjmp.a setjmp.o
  cp libandroid-setjmp.a "$STAGE/lib/"
} )

# ---------- 汇总 ----------
log "依赖构建完成"
ls "$STAGE/lib"/*.a 2>/dev/null | sed 's|.*/||' || true
echo "pc 文件:"
ls "$STAGE/lib/pkgconfig" 2>/dev/null | sed 's|^|  |' || true
