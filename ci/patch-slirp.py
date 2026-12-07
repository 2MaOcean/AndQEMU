#!/usr/bin/env python3
"""给 libslirp 打安卓补丁：RESOLV_CONF_PATH 支持环境变量 SLIRP_RESOLV_CONF 覆盖，
App 运行时把真实 DNS 写进自己的 resolv.conf 再通过环境变量传给 QEMU。"""
import sys, os

path = sys.argv[1] if len(sys.argv) > 1 else "src/slirp.c"
src = open(path, encoding="utf-8").read()

if "SLIRP_RESOLV_CONF" in src:
    print("slirp 已打过补丁，跳过")
    sys.exit(0)

marker = '#define RESOLV_CONF_PATH "/etc/resolv.conf"'
if src.count(marker) != 1:
    print("FATAL: 找不到唯一 RESOLV_CONF_PATH 定义（出现 %d 次）" % src.count(marker))
    sys.exit(1)

inject = (
    '#elif defined(__ANDROID__)\n'
    'static const char *slirp_resolv_conf_path(void) {\n'
    '    const char *e = getenv("SLIRP_RESOLV_CONF");\n'
    '    return (e && *e) ? e : "/etc/resolv.conf";\n'
    '}\n'
    '#define RESOLV_CONF_PATH slirp_resolv_conf_path()'
)

# 在该 define 前面的 #else 处插入 #elif 分支
idx = src.index(marker)
else_idx = src.rindex("#else", 0, idx)
src = src[:else_idx] + inject + "\n" + src[else_idx:]

open(path, "w", encoding="utf-8").write(src)
print("slirp resolv.conf 补丁完成:", path)
