package io.github.twomaocean.andqemu;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.SparseArray;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** VNC 屏幕：位图渲染 + 触摸→指针 + 物理键→keysym */
public class VncView extends View implements VncClient.Sink {

    public interface Listener {
        void onVncDesktop(String name, int w, int h);

        void onVncError(String msg);
    }

    private final Object lock = new Object();
    private int[] pix;
    private int fw, fh;
    private Bitmap bmp;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private VncClient client;
    private Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // 手势
    private float downX, downY;
    private long downAt;
    private boolean dragging, longFired;
    private long lastMoveSent;
    private final SparseArray<Integer> keySymByCode = new SparseArray<>();

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            longFired = true;
            float x = downX, y = downY;
            int[] fb = map(x, y);
            client.sendPointer(4, fb[0], fb[1]);
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    int[] f = map(x, y);
                    client.sendPointer(0, f[0], f[1]);
                }
            }, 70);
        }
    };

    public VncView(Context c) {
        super(c);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void attach(VncClient c) {
        client = c;
    }

    public boolean hasFrame() {
        return bmp != null;
    }

    // ---------------- Sink（客户端线程调用） ----------------

    @Override
    public void vncConnected(final String desktop, final int w, final int h) {
        if (listener != null) listener.onVncDesktop(desktop, w, h);
    }

    @Override
    public void vncInitFb(int w, int h) {
        synchronized (lock) {
            fw = w;
            fh = h;
            pix = new int[w * h];
            Bitmap old = bmp;
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            if (old != null) old.recycle();
        }
        postInvalidate();
    }

    @Override
    public void vncUpdate(int x, int y, int w, int h) {
        synchronized (lock) {
            if (bmp == null || pix == null) return;
            int cw = Math.min(w, fw - x), ch = Math.min(h, fh - y);
            if (cw <= 0 || ch <= 0) return;
            bmp.setPixels(pix, y * fw + x, fw, x, y, cw, ch);
        }
        postInvalidate();
    }

    @Override
    public int[] vncPix() {
        return pix;
    }

    @Override
    public int vncFbWidth() {
        return fw;
    }

    @Override
    public int vncFbHeight() {
        return fh;
    }

    @Override
    public void vncError(final String msg) {
        if (listener != null) listener.onVncError(msg);
    }

    // ---------------- 渲染 ----------------

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xFF0B0E14);
        synchronized (lock) {
            if (bmp == null) return;
            float vw = getWidth(), vh = getHeight();
            float s = Math.min(vw / fw, vh / fh);
            float dw = fw * s, dh = fh * s;
            dst.set((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f);
            canvas.drawBitmap(bmp, null, dst, paint);
        }
    }

    // ---------------- 触摸 → 指针 ----------------

    private int[] map(float vx, float vy) {
        int x, y;
        synchronized (lock) {
            float dw = Math.max(1f, dst.width()), dh = Math.max(1f, dst.height());
            x = (int) ((vx - dst.left) * fw / dw);
            y = (int) ((vy - dst.top) * fh / dh);
        }
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (x > 65535) x = 65535;
        if (y > 65535) y = 65535;
        return new int[]{x, y};
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (client == null) return false;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                downAt = System.currentTimeMillis();
                dragging = false;
                longFired = false;
                ui.removeCallbacks(longPress);
                ui.postDelayed(longPress, 600);
                int[] p = map(x, y);
                client.sendPointer(0, p[0], p[1]);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dist = (float) Math.hypot(x - downX, y - downY);
                if (!longFired && dist > 10) ui.removeCallbacks(longPress);
                long now = System.currentTimeMillis();
                if (!dragging && dist > 14 && now - downAt > 80) {
                    dragging = true;
                    int[] m = map(x, y);
                    client.sendPointer(1, m[0], m[1]);
                    lastMoveSent = now;
                } else if (dragging && now - lastMoveSent > 24) {
                    int[] m = map(x, y);
                    client.sendPointer(1, m[0], m[1]);
                    lastMoveSent = now;
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                ui.removeCallbacks(longPress);
                long now = System.currentTimeMillis();
                int[] u = map(x, y);
                if (longFired) {
                    // 右键已在 longPress 中发送
                } else if (dragging) {
                    client.sendPointer(0, u[0], u[1]);
                } else if (now - downAt < 550) {
                    client.sendPointer(1, u[0], u[1]);
                    final int fx = u[0], fy = u[1];
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            client.sendPointer(0, fx, fy);
                        }
                    }, 60);
                }
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    // ---------------- 键盘 ----------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (client == null) return super.dispatchKeyEvent(e);
        int action = e.getAction(), kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_HOME || kc == KeyEvent.KEYCODE_APP_SWITCH) {
            return super.dispatchKeyEvent(e);
        }
        if (action == KeyEvent.ACTION_MULTIPLE) {
            String s = e.getCharacters();
            if (s != null) {
                sendText(s);
                return true;
            }
        }
        if (action == KeyEvent.ACTION_DOWN) {
            int ks = KeyMap.fromKeyCode(kc, e.getMetaState());
            if (ks < 0) {
                int u = e.getUnicodeChar(e.getMetaState());
                ks = u > 0 ? KeyMap.fromChar((char) u) : -1;
            }
            if (ks > 0) {
                keySymByCode.put(kc, ks);
                client.sendKey(ks, true);
                return true;
            }
        } else if (action == KeyEvent.ACTION_UP) {
            Integer prev = keySymByCode.get(kc);
            if (prev != null) {
                keySymByCode.delete(kc);
                client.sendKey(prev, false);
                return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    public void sendText(String s) {
        if (client == null) return;
        for (int i = 0; i < s.length(); i++) {
            int ks = KeyMap.fromChar(s.charAt(i));
            if (ks > 0) {
                client.sendKey(ks, true);
                client.sendKey(ks, false);
            }
        }
    }

    public void ctrlAltDel() {
        if (client == null) return;
        client.sendKey(0xFFE3, true);
        client.sendKey(0xFFE9, true);
        client.sendKey(0xFFFF, true);
        client.sendKey(0xFFFF, false);
        client.sendKey(0xFFE9, false);
        client.sendKey(0xFFE3, false);
    }

    /** 截图保存，返回提示文本 */
    public String saveScreenshot(Context c) {
        Bitmap b;
        synchronized (lock) {
            if (bmp == null) return "当前没有画面";
            b = bmp.copy(Bitmap.Config.ARGB_8888, false);
        }
        String name = "andqemu-" + System.currentTimeMillis() + ".png";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AndQEMU");
                Uri u = c.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                OutputStream os = c.getContentResolver().openOutputStream(u);
                b.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.close();
                return "已保存到 图片/AndQEMU/" + name;
            } else {
                File d = new File(c.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "AndQEMU");
                d.mkdirs();
                File f = new File(d, name);
                FileOutputStream os = new FileOutputStream(f);
                b.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.close();
                return "已保存: " + f.getAbsolutePath();
            }
        } catch (Exception ex) {
            return "截图失败: " + ex.getMessage();
        } finally {
            b.recycle();
        }
    }
}
