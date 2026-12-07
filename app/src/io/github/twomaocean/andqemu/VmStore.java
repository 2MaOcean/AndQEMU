package io.github.twomaocean.andqemu;

import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 虚拟机文件与配置管理。目录结构: filesDir/vms/<id>/{config.json, *.iso|img|qcow2} */
public final class VmStore {

    private VmStore() {
    }

    public static File root(Context c) {
        return new File(c.getFilesDir(), "vms");
    }

    public static File dir(Context c, VmConfig cfg) {
        File d = new File(root(c), cfg.id);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    public static File sharedDir(Context c, VmConfig cfg) {
        File d = new File(dir(c, cfg), "shared");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    public static List<VmConfig> loadAll(Context c) {
        List<VmConfig> out = new ArrayList<>();
        File[] ds = root(c).listFiles();
        if (ds != null) {
            for (File d : ds) {
                File f = new File(d, "config.json");
                if (f.isFile()) {
                    try {
                        out.add(VmConfig.fromJson(readText(f)));
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    public static VmConfig load(Context c, String id) {
        File f = new File(new File(root(c), id), "config.json");
        if (f.isFile()) {
            try {
                return VmConfig.fromJson(readText(f));
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static void save(Context c, VmConfig cfg) {
        dir(c, cfg);
        writeText(new File(dir(c, cfg), "config.json"), cfg.toJsonString());
    }

    public static String newId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    public static VmConfig create(Context c, String name) {
        VmConfig cfg = new VmConfig();
        cfg.id = newId();
        cfg.name = (name == null || name.trim().isEmpty()) ? "虚拟机-" + cfg.id : name.trim();
        dir(c, cfg);
        save(c, cfg);
        return cfg;
    }

    public static void delete(Context c, VmConfig cfg) {
        deleteR(new File(root(c), cfg.id));
    }

    /** 从 SAF Uri 导入文件到 vm 目录，返回保存的文件名 */
    public static String importUri(Context c, VmConfig cfg, Uri uri) throws IOException {
        String name = queryName(c, uri);
        if (name == null || name.trim().isEmpty()) name = "image.bin";
        name = name.replaceAll("[/\\\\]", "_");
        File dst = new File(dir(c, cfg), name);
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("无法打开所选文件");
        try {
            copy(in, new FileOutputStream(dst));
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return name;
    }

    /** 用内置 qemu-img 创建 qcow2 磁盘，返回 null=成功 */
    public static String createDisk(Context c, VmConfig cfg, long sizeGB) {
        String path = new File(dir(c, cfg), "disk.qcow2").getAbsolutePath();
        return QemuLauncher.runQemuImg(c, new String[]{"create", "-f", "qcow2", path, sizeGB + "G"});
    }

    public static File pcbiosDir(Context c) {
        return new File(c.getFilesDir(), "pcbios");
    }

    /** 释放内置 pc-bios（assets/pcbios.zip），版本变化时重释放 */
    public static synchronized void ensurePcBios(Context c) throws IOException {
        File dir = pcbiosDir(c);
        File marker = new File(dir, ".ver");
        String want = "" + appVersion(c) + "-" + pkgVer(c);
        if (marker.isFile() && want.equals(readText(marker).trim()) && new File(dir, "bios-256k.bin").isFile()) {
            return;
        }
        deleteR(dir);
        dir.mkdirs();
        InputStream in = c.getAssets().open("pcbios.zip");
        ZipInputStream z = new ZipInputStream(in);
        byte[] buf = new byte[1 << 16];
        try {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String n = e.getName().replace('\\', '/');
                if (n.contains("..")) continue;
                File out = new File(dir, n);
                out.getParentFile().mkdirs();
                FileOutputStream fo = new FileOutputStream(out);
                int r;
                while ((r = z.read(buf)) > 0) fo.write(buf, 0, r);
                fo.close();
            }
        } finally {
            z.close();
        }
        writeText(marker, want);
    }

    /** 写 resolv.conf（slirp 用），返回文件路径 */
    public static File writeResolvConf(Context c) {
        File etc = new File(c.getFilesDir(), "etc");
        etc.mkdirs();
        File f = new File(etc, "resolv.conf");
        StringBuilder sb = new StringBuilder("# generated by AndQEMU\n");
        int n = 0;
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network act = cm.getActiveNetwork();
                Network[] nets = act != null ? new Network[]{act} : cm.getAllNetworks();
                for (Network net : nets) {
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp == null) continue;
                    for (java.net.InetAddress a : lp.getDnsServers()) {
                        String s = a.getHostAddress();
                        if (s != null && !s.isEmpty()) {
                            sb.append("nameserver ").append(s).append('\n');
                            if (++n >= 4) break;
                        }
                    }
                    if (n >= 4) break;
                }
            }
        } catch (Exception ignored) {
        }
        if (n == 0) sb.append("nameserver 8.8.8.8\nnameserver 1.1.1.1\n");
        writeText(f, sb.toString());
        return f;
    }

    public static String human(long b) {
        if (b >= 1073741824L) return String.format("%.2f GB", b / 1073741824.0);
        if (b >= 1048576L) return String.format("%.1f MB", b / 1048576.0);
        if (b >= 1024L) return String.format("%.0f KB", b / 1024.0);
        return b + " B";
    }

    // ---------- 基础工具 ----------

    static int appVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    static String pkgVer(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private static String queryName(Context c, Uri uri) {
        Cursor cur = c.getContentResolver().query(uri, null, null, null, null);
        if (cur == null) return null;
        try {
            int i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (i >= 0 && cur.moveToFirst()) return cur.getString(i);
        } finally {
            cur.close();
        }
        return null;
    }

    static String readText(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int r;
            while ((r = in.read(b)) > 0) bo.write(b, 0, r);
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    static void writeText(File f, String s) {
        try {
            FileOutputStream o = new FileOutputStream(f);
            o.write(s.getBytes("UTF-8"));
            o.close();
        } catch (IOException ignored) {
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        int r;
        try {
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
        } finally {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    static void deleteR(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) deleteR(c);
        f.delete();
    }
}
