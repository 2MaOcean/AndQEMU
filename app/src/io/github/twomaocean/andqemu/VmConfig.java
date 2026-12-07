package io.github.twomaocean.andqemu;

import org.json.JSONException;
import org.json.JSONObject;

/** 虚拟机配置（对应 vm 目录下的 config.json） */
public class VmConfig {
    public String id;
    public String name = "新虚拟机";
    public String arch = "x86_64";      // x86_64 | i386
    public int memMB = 512;
    public int smp = 2;
    public String cdrom = null;          // vmDir 内的文件名，null=空
    public String hda = null;
    public String fda = null;
    public boolean nicUser = true;       // slirp 用户态网络
    public boolean tablet = true;        // USB 平板鼠标（绝对定位）
    public boolean shared9p = false;     // 9p 共享目录
    public boolean snapshot = false;     // -snapshot 临时模式
    public String extraArgs = "";

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("arch", arch);
            o.put("memMB", memMB);
            o.put("smp", smp);
            o.put("cdrom", cdrom == null ? JSONObject.NULL : cdrom);
            o.put("hda", hda == null ? JSONObject.NULL : hda);
            o.put("fda", fda == null ? JSONObject.NULL : fda);
            o.put("nicUser", nicUser);
            o.put("tablet", tablet);
            o.put("shared9p", shared9p);
            o.put("snapshot", snapshot);
            o.put("extraArgs", extraArgs);
        } catch (JSONException ignored) {
        }
        return o;
    }

    public String toJsonString() {
        return toJson().toString();
    }

    public static VmConfig fromJson(String s) {
        VmConfig c = new VmConfig();
        try {
            JSONObject o = new JSONObject(s);
            c.id = o.optString("id", c.id);
            c.name = o.optString("name", c.name);
            c.arch = o.optString("arch", c.arch);
            c.memMB = o.optInt("memMB", c.memMB);
            c.smp = o.optInt("smp", c.smp);
            c.cdrom = o.isNull("cdrom") ? null : o.optString("cdrom");
            c.hda = o.isNull("hda") ? null : o.optString("hda");
            c.fda = o.isNull("fda") ? null : o.optString("fda");
            c.nicUser = o.optBoolean("nicUser", true);
            c.tablet = o.optBoolean("tablet", true);
            c.shared9p = o.optBoolean("shared9p", false);
            c.snapshot = o.optBoolean("snapshot", false);
            c.extraArgs = o.optString("extraArgs", "");
        } catch (JSONException ignored) {
        }
        return c;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(arch);
        sb.append(" · ").append(memMB).append("MB · ").append(smp).append(" 核 · ");
        int n = 0;
        if (hda != null) n++;
        if (cdrom != null) n++;
        if (fda != null) n++;
        sb.append(n == 0 ? "未挂介质" : (n + " 个介质"));
        return sb.toString();
    }
}
