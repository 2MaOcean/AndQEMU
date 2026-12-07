package io.github.twomaocean.andqemu;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;

public class VmActivity extends Activity implements VncView.Listener {

    private VmConfig cfg;
    private QemuLauncher.RunningVm vm;
    private VncClient vnc;
    private volatile boolean closed;
    private boolean paused, serialMode, textMode, userClosed;

    private VncView vncView;
    private TextView tvState, serialOut;
    private ScrollView serialPanel;
    private View inputBar;
    private EditText etIn;
    private Button btnPause;
    private ProgressBar progress;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final StringBuilder serialBuf = new StringBuilder();
    private boolean serialPaintPending;
    private final ArrayDeque<String> errLog = new ArrayDeque<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_vm);
        cfg = VmStore.load(this, getIntent().getStringExtra("id"));
        if (cfg == null) {
            Toast.makeText(this, "配置不存在", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        vncView = findViewById(R.id.vnc);
        tvState = findViewById(R.id.tv_state);
        serialOut = findViewById(R.id.serial_out);
        serialPanel = findViewById(R.id.serial_panel);
        inputBar = findViewById(R.id.input_bar);
        etIn = findViewById(R.id.et_in);
        btnPause = findViewById(R.id.btn_pause);
        progress = findViewById(R.id.progress);
        ((TextView) findViewById(R.id.tv_title)).setText(cfg.name + " · "
                + ("i386".equals(cfg.arch) ? "i386" : "x86_64") + " · " + cfg.memMB + "MB");
        vncView.setListener(this);
        vncView.requestFocus();

        btnPause.setOnClickListener(v -> togglePause());
        findViewById(R.id.btn_cad).setOnClickListener(v -> vncView.ctrlAltDel());
        findViewById(R.id.btn_kbd).setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        });
        findViewById(R.id.btn_text).setOnClickListener(v -> {
            textMode = !textMode;
            updateInputBar();
        });
        findViewById(R.id.btn_cd).setOnClickListener(v -> showCdDialog());
        findViewById(R.id.btn_serial).setOnClickListener(v -> {
            serialMode = !serialMode;
            serialPanel.setVisibility(serialMode ? View.VISIBLE : View.GONE);
            vncView.setVisibility(serialMode ? View.GONE : View.VISIBLE);
            updateInputBar();
            if (serialMode) paintSerial(true);
        });
        findViewById(R.id.btn_shot).setOnClickListener(v -> new Thread(() -> {
            final String msg = vncView.saveScreenshot(VmActivity.this);
            ui.post(() -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show());
        }).start());
        findViewById(R.id.btn_log).setOnClickListener(v -> showLog());
        findViewById(R.id.btn_power).setOnClickListener(v -> showPowerDialog());
        findViewById(R.id.btn_send).setOnClickListener(v -> sendInput());
        etIn.setOnEditorActionListener((tv, actionId, ev) -> {
            sendInput();
            return true;
        });

        QemuLauncher.RunningVm alive = QemuLauncher.running(cfg.id);
        if (alive != null && alive.process != null && alive.process.isAlive()) {
            attach(alive);
        } else {
            boot();
        }
    }

    private void boot() {
        tvState.setText("启动中…");
        new Thread(() -> {
            try {
                VmStore.ensurePcBios(this);
                final QemuLauncher.RunningVm started = QemuLauncher.start(this, cfg);
                ui.post(() -> attach(started));
            } catch (final Exception e) {
                ui.post(() -> {
                    progress.setVisibility(View.GONE);
                    tvState.setText("启动失败");
                    new AlertDialog.Builder(this)
                            .setTitle("QEMU 启动失败")
                            .setMessage(String.valueOf(e))
                            .setPositiveButton("返回", (d, w) -> finish())
                            .show();
                });
            }
        }).start();
    }

    private void attach(QemuLauncher.RunningVm vm) {
        this.vm = vm;
        progress.setVisibility(View.GONE);
        tvState.setText("连接 VNC…");
        startVnc();
        startSerial();
        startWatchdog();
    }

    // ---------------- VNC ----------------

    private void startVnc() {
        vnc = new VncClient("127.0.0.1", vm.vncPort, vncView);
        vncView.attach(vnc);
        vnc.start();
    }

    private void reconnectVnc() {
        ui.postDelayed(() -> {
            if (closed || vm == null || vm.process == null || !vm.process.isAlive()) return;
            try {
                vnc.stop();
            } catch (Exception ignored) {
            }
            startVnc();
        }, 900);
    }

    @Override
    public void onVncDesktop(String name, int w, int h) {
        ui.post(() -> {
            tvState.setText("运行中 · " + w + "×" + h);
            tvState.setTextColor(0xFF3FC878);
        });
    }

    @Override
    public void onVncError(String msg) {
        if (closed) return;
        ui.post(() -> tvState.setText("等待 QEMU…"));
        reconnectVnc();
    }

    // ---------------- 串口 ----------------

    private void startSerial() {
        final InputStream is = vm.process.getInputStream();
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            try {
                int r;
                while (!closed && (r = is.read(buf)) > 0) {
                    String s = new String(buf, 0, r, "ISO-8859-1");
                    synchronized (serialBuf) {
                        serialBuf.append(s);
                        if (serialBuf.length() > 300000) serialBuf.delete(0, 150000);
                    }
                    ui.post(this::paintSerialLazy);
                }
            } catch (Exception ignored) {
            }
        }, "serial-read");
        t.setDaemon(true);
        t.start();
    }

    private void paintSerialLazy() {
        if (serialPaintPending) return;
        serialPaintPending = true;
        ui.postDelayed(() -> {
            serialPaintPending = false;
            paintSerial(false);
        }, 120);
    }

    private void paintSerial(boolean forceScroll) {
        String text;
        synchronized (serialBuf) {
            text = serialBuf.toString();
        }
        serialOut.setText(text.replace("\r\n", "\n").replace("\r", "\n"));
        serialOut.post(() -> serialPanel.fullScroll(View.FOCUS_DOWN));
    }

    private void sendInput() {
        String s = etIn.getText().toString();
        etIn.setText("");
        if (s.isEmpty()) return;
        if (serialMode && vm != null) {
            try {
                OutputStream os = vm.process.getOutputStream();
                os.write((s + "\n").getBytes("ISO-8859-1"));
                os.flush();
            } catch (Exception e) {
                Toast.makeText(this, "串口写入失败", Toast.LENGTH_SHORT).show();
            }
        } else if (vncView != null) {
            vncView.sendText(s + "\n");
        }
    }

    private void updateInputBar() {
        boolean show = serialMode || textMode;
        inputBar.setVisibility(show ? View.VISIBLE : View.GONE);
        etIn.setHint(serialMode ? "发送到串口（Enter 发送）" : "注入文本到虚拟机键盘");
    }

    private void togglePause() {
        if (vm == null) return;
        paused = !paused;
        QemuLauncher.monCmd(vm.monPort, paused ? "stop" : "cont");
        btnPause.setText(paused ? "继续" : "暂停");
        tvState.setText(paused ? "已暂停" : "运行中");
    }

    // ---------------- 光盘 / 电源 / 日志 ----------------

    private void showCdDialog() {
        if (vm == null) return;
        new AlertDialog.Builder(this)
                .setTitle("光驱 (ide1-cd0)")
                .setItems(new String[]{"弹出光盘", "换入 ISO…"}, (d, w) -> {
                    if (w == 0) {
                        QemuLauncher.monCmd(vm.monPort, "eject -f ide1-cd0");
                        Toast.makeText(this, "已弹出", Toast.LENGTH_SHORT).show();
                    } else {
                        pickIso();
                    }
                }).show();
    }

    private static final int REQ_ISO = 21;

    private void pickIso() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        startActivityForResult(it, REQ_ISO);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_ISO || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(() -> {
            try {
                String name = VmStore.importUri(this, cfg, uri);
                String path = new File(VmStore.dir(this, cfg), name).getAbsolutePath();
                QemuLauncher.monCmd(vm.monPort, "eject -f ide1-cd0");
                QemuLauncher.monCmd(vm.monPort, "change ide1-cd0 " + path);
                ui.post(() -> Toast.makeText(this, "已换入: " + name, Toast.LENGTH_SHORT).show());
            } catch (final Exception e) {
                ui.post(() -> Toast.makeText(this, "换盘失败: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void showPowerDialog() {
        if (vm == null) return;
        new AlertDialog.Builder(this)
                .setTitle("电源")
                .setItems(new String[]{"正常关机（ACPI）", "强制结束进程"}, (d, w) -> {
                    if (w == 0) {
                        QemuLauncher.monCmd(vm.monPort, "system_powerdown");
                        tvState.setText("关机中…");
                    } else {
                        userClosed = true;
                        QemuLauncher.kill(vm);
                    }
                }).show();
    }

    private void showLog() {
        StringBuilder sb = new StringBuilder();
        synchronized (errLog) {
            for (String l : errLog) sb.append(l).append('\n');
        }
        if (sb.length() == 0) sb.append("（暂无 QEMU 输出）");
        new AlertDialog.Builder(this)
                .setTitle("QEMU 输出")
                .setMessage(sb.toString())
                .setPositiveButton("关闭", null).show();
    }

    // ---------------- 守护 ----------------

    private void startWatchdog() {
        final Process p = vm.process;
        Thread t = new Thread(() -> {
            int code = -1;
            try {
                code = p.waitFor();
            } catch (Exception ignored) {
            }
            // 顺带收集 stderr
            QemuLauncher.RUNNING.remove(cfg.id);
            if (closed) return;
            final int fc = code;
            ui.post(() -> {
                tvState.setText("已退出 (code " + fc + ")");
                tvState.setTextColor(0xFFE86060);
                try {
                    vnc.stop();
                } catch (Exception ignored) {
                }
                if (!userClosed) {
                    StringBuilder sb = new StringBuilder("QEMU 已退出，返回码 " + fc + "\n\n");
                    synchronized (errLog) {
                        for (String l : errLog) sb.append(l).append('\n');
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("虚拟机已退出")
                            .setMessage(sb.length() > 6000 ? sb.substring(0, 6000) + "\n…" : sb.toString())
                            .setPositiveButton("返回列表", (d, w) -> finish())
                            .setNegativeButton("留在本页", null)
                            .show();
                }
            });
        }, "vm-watchdog");
        t.setDaemon(true);
        t.start();
        // stderr 收集线程
        Thread et = new Thread(() -> {
            try {
                InputStream is = p.getErrorStream();
                byte[] buf = new byte[4096];
                int r;
                while ((r = is.read(buf)) > 0) {
                    String[] lines = new String(buf, 0, r, "ISO-8859-1").split("\n");
                    synchronized (errLog) {
                        for (String l : lines) {
                            if (l.trim().isEmpty()) continue;
                            errLog.addLast(l);
                            while (errLog.size() > 200) errLog.pollFirst();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }, "vm-stderr");
        et.setDaemon(true);
        et.start();
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setTitle("离开虚拟机")
                .setMessage("虚拟机可以继续在后台运行。")
                .setPositiveButton("后台运行", (d, w) -> finish())
                .setNegativeButton("关闭虚拟机", (d, w) -> {
                    userClosed = true;
                    QemuLauncher.kill(vm);
                    finish();
                })
                .setNeutralButton("取消", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        closed = true;
        try {
            vnc.stop();
        } catch (Exception ignored) {
        }
        if (isFinishing() && userClosed && vm != null) {
            QemuLauncher.kill(vm);
        }
        super.onDestroy();
    }
}
