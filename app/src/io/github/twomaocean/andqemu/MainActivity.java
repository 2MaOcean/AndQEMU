package io.github.twomaocean.andqemu;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_CD = 11, REQ_HDA = 12, REQ_FDA = 13;

    private final List<VmConfig> vms = new ArrayList<>();
    private BaseAdapter adapter;
    // 编辑对话框中的待处理导入槽
    private VmConfig editing;
    private TextView tvCd, tvHda, tvFda;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        ListView list = findViewById(R.id.list);
        TextView empty = findViewById(R.id.empty);
        adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return vms.size();
            }

            @Override
            public Object getItem(int i) {
                return vms.get(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int i, View cv, ViewGroup parent) {
                if (cv == null) {
                    cv = getLayoutInflater().inflate(R.layout.item_vm, parent, false);
                }
                final VmConfig cfg = vms.get(i);
                ((TextView) cv.findViewById(R.id.tv_name)).setText(cfg.name);
                ((TextView) cv.findViewById(R.id.tv_sub)).setText(cfg.describe());
                Button run = cv.findViewById(R.id.btn_run);
                Button more = cv.findViewById(R.id.btn_more);
                run.setOnClickListener(v -> launch(cfg));
                more.setOnClickListener(v -> showMenu(v, cfg));
                cv.setOnClickListener(v -> launch(cfg));
                return cv;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, l) -> launch(vms.get(i)));
        findViewById(R.id.btn_new).setOnClickListener(v -> openEditor(null));
        refresh(empty);
    }

    private void refresh(TextView empty) {
        vms.clear();
        vms.addAll(VmStore.loadAll(this));
        if (empty != null) empty.setVisibility(vms.isEmpty() ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private void launch(VmConfig cfg) {
        startActivity(new Intent(this, VmActivity.class).putExtra("id", cfg.id));
    }

    private void showMenu(View anchor, final VmConfig cfg) {
        PopupMenu pm = new PopupMenu(this, anchor);
        pm.getMenu().add("编辑");
        pm.getMenu().add("删除");
        pm.setOnMenuItemClickListener(item -> {
            if ("删除".equals(item.getTitle().toString())) {
                new AlertDialog.Builder(this)
                        .setTitle("删除虚拟机")
                        .setMessage("确定删除「" + cfg.name + "」及其全部磁盘镜像？不可恢复。")
                        .setPositiveButton("删除", (d, w) -> {
                            QemuLauncher.kill(QemuLauncher.running(cfg.id));
                            VmStore.delete(this, cfg);
                            refresh((TextView) findViewById(R.id.empty));
                        })
                        .setNegativeButton("取消", null).show();
            } else {
                openEditor(cfg);
            }
            return true;
        });
        pm.show();
    }

    // ---------------- 新建/编辑 ----------------

    private void openEditor(VmConfig cfg) {
        editing = cfg == null ? new VmConfig() : VmConfig.fromJson(cfg.toJsonString());
        if (cfg == null) editing.id = null;

        View v = getLayoutInflater().inflate(R.layout.dialog_vm, null);
        final EditText etName = v.findViewById(R.id.et_name);
        final Spinner spArch = v.findViewById(R.id.sp_arch);
        final Spinner spMem = v.findViewById(R.id.sp_mem);
        final Spinner spSmp = v.findViewById(R.id.sp_smp);
        tvCd = v.findViewById(R.id.tv_cd);
        tvHda = v.findViewById(R.id.tv_hda);
        tvFda = v.findViewById(R.id.tv_fda);
        final EditText etGb = v.findViewById(R.id.et_disk_gb);
        final CheckBox cbNic = v.findViewById(R.id.cb_nic);
        final CheckBox cbTablet = v.findViewById(R.id.cb_tablet);
        final CheckBox cbShared = v.findViewById(R.id.cb_shared);
        final CheckBox cbSnap = v.findViewById(R.id.cb_snapshot);
        final EditText etExtra = v.findViewById(R.id.et_extra);

        etName.setText(editing.name);
        fill(spArch, new String[]{"x86_64（64 位）", "i386（32 位）"}, "i386".equals(editing.arch) ? 1 : 0);
        fill(spMem, new String[]{"256 MB", "512 MB", "1024 MB", "2048 MB", "4096 MB"}, memIndex(editing.memMB));
        fill(spSmp, new String[]{"1 核", "2 核", "4 核", "6 核", "8 核"}, smpIndex(editing.smp));
        cbNic.setChecked(editing.nicUser);
        cbTablet.setChecked(editing.tablet);
        cbShared.setChecked(editing.shared9p);
        cbSnap.setChecked(editing.snapshot);
        etExtra.setText(editing.extraArgs);
        etGb.setText("8");
        syncLabels();

        v.findViewById(R.id.btn_cd_import).setOnClickListener(x -> pick(REQ_CD));
        v.findViewById(R.id.btn_cd_clear).setOnClickListener(x -> {
            editing.cdrom = null;
            syncLabels();
        });
        v.findViewById(R.id.btn_hda_import).setOnClickListener(x -> pick(REQ_HDA));
        v.findViewById(R.id.btn_hda_clear).setOnClickListener(x -> {
            editing.hda = null;
            syncLabels();
        });
        v.findViewById(R.id.btn_fda_import).setOnClickListener(x -> pick(REQ_FDA));
        v.findViewById(R.id.btn_fda_clear).setOnClickListener(x -> {
            editing.fda = null;
            syncLabels();
        });
        v.findViewById(R.id.btn_hda_create).setOnClickListener(x -> {
            long gb;
            try {
                gb = Long.parseLong(etGb.getText().toString().trim());
            } catch (Exception e) {
                gb = 8;
            }
            if (gb < 1) gb = 1;
            if (gb > 200) gb = 200;
            final long fgb = gb;
            final VmConfig target = editing;
            if (target.id == null) {
                Toast.makeText(this, "请先保存（确定）后再创建磁盘", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "创建 qcow2 " + fgb + "GB …", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    final String err = VmStore.createDisk(MainActivity.this, target, fgb);
                    runOnUiThread(() -> {
                        if (err != null) {
                            Toast.makeText(MainActivity.this, err, Toast.LENGTH_LONG).show();
                        } else {
                            target.hda = "disk.qcow2";
                            syncLabels();
                            Toast.makeText(MainActivity.this, "磁盘已创建", Toast.LENGTH_SHORT).show();
                        }
                    });
                }).start();
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(cfg == null ? "新建虚拟机" : "编辑虚拟机")
                .setView(v)
                .setPositiveButton("保存", (d, w) -> {
                    editing.name = etName.getText().toString().trim();
                    if (editing.name.isEmpty()) editing.name = "虚拟机";
                    editing.arch = spArch.getSelectedItemPosition() == 1 ? "i386" : "x86_64";
                    editing.memMB = memValue(spMem.getSelectedItemPosition());
                    editing.smp = smpValue(spSmp.getSelectedItemPosition());
                    editing.nicUser = cbNic.isChecked();
                    editing.tablet = cbTablet.isChecked();
                    editing.shared9p = cbShared.isChecked();
                    editing.snapshot = cbSnap.isChecked();
                    editing.extraArgs = etExtra.getText().toString().trim();
                    if (editing.id == null) editing.id = VmStore.newId();
                    VmStore.save(this, editing);
                    refresh((TextView) findViewById(R.id.empty));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void syncLabels() {
        tvCd.setText(editing.cdrom == null ? "（空）" : editing.cdrom);
        tvHda.setText(editing.hda == null ? "（空）" : editing.hda);
        tvFda.setText(editing.fda == null ? "（空）" : editing.fda);
    }

    private void pick(int req) {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        try {
            startActivityForResult(it, req);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            String name;
            if (req == REQ_CD) {
                name = VmStore.importUri(this, editing, uri);
                editing.cdrom = name;
            } else if (req == REQ_HDA) {
                name = VmStore.importUri(this, editing, uri);
                editing.hda = name;
            } else if (req == REQ_FDA) {
                name = VmStore.importUri(this, editing, uri);
                editing.fda = name;
            } else {
                return;
            }
            Toast.makeText(this, "已导入: " + name, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "导入失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        syncLabels();
    }

    private void fill(Spinner sp, String[] items, int sel) {
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(Math.max(0, Math.min(items.length - 1, sel)));
    }

    private static int memIndex(int mb) {
        return mb <= 256 ? 0 : mb <= 512 ? 1 : mb <= 1024 ? 2 : mb <= 2048 ? 3 : 4;
    }

    private static int memValue(int i) {
        return new int[]{256, 512, 1024, 2048, 4096}[i];
    }

    private static int smpIndex(int n) {
        return n <= 1 ? 0 : n <= 2 ? 1 : n <= 4 ? 2 : n <= 6 ? 3 : 4;
    }

    private static int smpValue(int i) {
        return new int[]{1, 2, 4, 6, 8}[i];
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh((TextView) findViewById(R.id.empty));
    }
}
