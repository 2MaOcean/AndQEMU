package io.github.twomaocean.andqemu;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** QEMU 进程生命周期：参数拼装、启动、monitor 命令、qemu-img 调用 */
public final class QemuLauncher {

    public static class RunningVm {
        public Process process;
        public VmConfig cfg;
        public int vncPort, monPort;
    }

    /** 存活中的虚拟机（Activity 销毁后进程可继续后台运行，重进时重新挂接） */
    public static final Map<String, RunningVm> RUNNING = new HashMap<>();

    private QemuLauncher() {
    }

    public static String nativeLibDir(Context c) {
        return c.getApplicationInfo().nativeLibraryDir;
    }

    public static File sysBin(Context c, String arch) {
        String n = "i386".equals(arch) ? "libqemu_sys_i386.so" : "libqemu_sys_x64.so";
        return new File(nativeLibDir(c), n);
    }

    public static File imgBin(Context c) {
        return new File(nativeLibDir(c), "libqemu_img.so");
    }

    public static int freePort() {
        try {
            ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            int p = s.getLocalPort();
            s.close();
            return p;
        } catch (Exception e) {
            return 5900 + (int) (Math.random() * 500);
        }
    }

    /** 拼装 qemu-system-* 参数 */
    public static List<String> buildArgs(Context c, VmConfig cfg, int vncPort, int monPort) {
        File dir = VmStore.dir(c, cfg);
        List<String> a = new ArrayList<>();
        a.add(sysBin(c, cfg.arch).getAbsolutePath());
        a.add("-L"); a.add(VmStore.pcbiosDir(c).getAbsolutePath());
        a.add("-name"); a.add("AndQEMU-" + cfg.name);
        a.add("-machine"); a.add("pc,accel=kvm:tcg");
        a.add("-m"); a.add(String.valueOf(cfg.memMB));
        a.add("-smp"); a.add(String.valueOf(cfg.smp));
        a.add("-vga"); a.add("std");
        if (cfg.hda != null) {
            a.add("-drive"); a.add("file=" + new File(dir, cfg.hda).getAbsolutePath() + ",index=0,media=disk,if=ide");
        }
        if (cfg.cdrom != null) {
            a.add("-drive"); a.add("file=" + new File(dir, cfg.cdrom).getAbsolutePath() + ",index=2,media=cdrom,if=ide");
        }
        if (cfg.fda != null) {
            a.add("-fda"); a.add(new File(dir, cfg.fda).getAbsolutePath());
        }
        a.add("-boot"); a.add(cfg.hda != null ? "c" : "d");
        a.add("-nic");
        a.add(cfg.nicUser ? "user,model=e1000" : "none");
        a.add("-vnc"); a.add("127.0.0.1::" + vncPort);
        a.add("-monitor"); a.add("tcp:127.0.0.1:" + monPort + ",server,nowait");
        a.add("-serial"); a.add("stdio");
        if (cfg.tablet) {
            a.add("-usb"); a.add("-device"); a.add("usb-tablet");
        }
        if (cfg.shared9p) {
            a.add("-virtfs"); a.add("local,path=" + VmStore.sharedDir(c, cfg).getAbsolutePath()
                    + ",mount_tag=host9p,security_model=none,id=host9p");
        }
        if (cfg.snapshot) a.add("-snapshot");
        if (cfg.extraArgs != null && !cfg.extraArgs.trim().isEmpty()) {
            for (String t : cfg.extraArgs.trim().split("\\s+")) a.add(t);
        }
        return a;
    }

    /** 启动虚拟机进程（串口=stdout，日志=stderr） */
    public static RunningVm start(Context c, VmConfig cfg) throws Exception {
        File dir = VmStore.dir(c, cfg);
        int vncPort = freePort(), monPort = freePort();
        List<String> args = buildArgs(c, cfg, vncPort, monPort);
        ProcessBuilder pb = new ProcessBuilder(args);
        pb.directory(dir);
        pb.environment().put("HOME", dir.getAbsolutePath());
        pb.environment().put("TMPDIR", c.getCacheDir().getAbsolutePath());
        pb.environment().put("SLIRP_RESOLV_CONF", VmStore.writeResolvConf(c).getAbsolutePath());
        pb.environment().put("PATH", "/system/bin");
        Process p = pb.start();
        RunningVm vm = new RunningVm();
        vm.process = p;
        vm.cfg = cfg;
        vm.vncPort = vncPort;
        vm.monPort = monPort;
        RUNNING.put(cfg.id, vm);
        return vm;
    }

    public static RunningVm running(String id) {
        return RUNNING.get(id);
    }

    public static void kill(RunningVm vm) {
        if (vm != null && vm.process != null) vm.process.destroy();
        if (vm != null && vm.cfg != null) RUNNING.remove(vm.cfg.id);
    }

    /** 运行 qemu-img（阻塞），返回 null=成功 */
    public static String runQemuImg(Context c, String[] imgArgs) {
        try {
            List<String> a = new ArrayList<>();
            a.add(imgBin(c).getAbsolutePath());
            for (String x : imgArgs) a.add(x);
            ProcessBuilder pb = new ProcessBuilder(a);
            pb.environment().put("TMPDIR", c.getCacheDir().getAbsolutePath());
            Process p = pb.start();
            BufferedReader err = new BufferedReader(new InputStreamReader(p.getErrorStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = err.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 4000) break;
            }
            int code = p.waitFor();
            if (code == 0) return null;
            return "qemu-img 退出 " + code + ": " + sb;
        } catch (Exception e) {
            return e.toString();
        }
    }

    /** 向 HMP monitor 发命令（阻塞，短超时），返回响应文本 */
    public static String monCmd(int port, String cmd) {
        Socket s = null;
        try {
            s = new Socket("127.0.0.1", port);
            s.setSoTimeout(1200);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
            StringBuilder sb = new StringBuilder();
            drain(r, sb, 400);               // 吃掉欢迎语
            s.getOutputStream().write((cmd + "\n").getBytes("ISO-8859-1"));
            s.getOutputStream().flush();
            drain(r, sb, 900);               // 读响应
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            try {
                if (s != null) s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void drain(BufferedReader r, StringBuilder sb, long budgetMs) throws Exception {
        long end = System.currentTimeMillis() + budgetMs;
        while (System.currentTimeMillis() < end) {
            try {
                String line = r.readLine();
                if (line == null) return;
                sb.append(line).append('\n');
                if (line.trim().endsWith("(qemu)")) return;
            } catch (java.net.SocketTimeoutException e) {
                return; // 超时即认为没有更多输出
            }
        }
    }
}
