# AndQEMU

安卓原生 **QEMU 虚拟机**（UTM 风格）：把 QEMU(TCG) 直接打包进 APK，无 root、无 WebView，
原生界面管理虚拟机，内嵌 **VNC 客户端** 显示屏幕 + **串口终端**。

## 功能（v0.1）

- **QEMU 11.1.4**（Termux 安卓补丁集）交叉编译 arm64，打包为 jniLibs（`libqemu_sys_x64.so` 等，
  装到 nativeLibraryDir 后可直接 exec，不受 Android 10+ W^X exec 限制）
- 目标机：`x86_64` 与 `i386`（softmmu，纯 TCG，加速链 `kvm:tcg`）
- 虚拟机管理：新建 / 编辑 / 删除，配置存 `filesDir/vms/<id>/config.json`
- 磁盘：qcow2（内置 qemu-img 创建）/ 导入 ISO、IMG、qcow2（SAF 文件选择器）
- 显示：RFB 3.8 VNC 客户端（hextile/raw），触摸=鼠标（长按=右键），软键盘 + 文本注入条
- 串口：QEMU stdout 直出串口终端（`-serial stdio`）
- 网卡：slirp 用户态网络（自动写 resolv.conf，guest 内 DNS 可用）；可关
- QEMU monitor（TCP 本地）：暂停/继续、Ctrl+Alt+Del、热插光盘、关机
- BIOS：qemu 官方 pc-bios 打进 assets，首次运行释放

## CI

GitHub Actions（`.github/workflows/build.yml`）：NDK 交叉编译 zlib → libiconv → libffi →
pcre2 → pixman → glib → libslirp → android-shmem → QEMU，再 aapt2+javac+d8+apksigner 打包 APK，
自动发布到 pre-release tag **ci**：

```
https://github.com/2MaOcean/AndQEMU/releases/download/ci/AndQEMU.apk
```

## 本地构建

```bash
bash ci/build-deps.sh            # 需要 NDK（环境变量 ANDROID_NDK_HOME）
bash ci/build-qemu.sh            # 产出 app/jniLibs/arm64-v8a/*.so
bash build.sh <android.jar> <build-tools/bin> out
```

## 致谢

- [QEMU](https://www.qemu.org/)（GPL-2.0）；安卓补丁集来自 [termux-packages](https://github.com/termux/termux-packages)
- [termux/libandroid-shmem](https://github.com/termux/libandroid-shmem)、termux setjmp-aarch64 修复
- 界面与产品形态参考 UTM
