package io.github.twomaocean.andqemu;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** 极简 RFB 3.8 客户端：None 认证，32bpp LE (R16/G8/B0)，支持 raw / hextile / NewFBSize / LastRect */
public class VncClient {

    public interface Sink {
        void vncConnected(String desktop, int w, int h);

        void vncInitFb(int w, int h);

        void vncUpdate(int x, int y, int w, int h);

        int[] vncPix();

        int vncFbWidth();

        int vncFbHeight();

        void vncError(String msg);
    }

    private final String host;
    private final int port;
    private final Sink sink;
    private final Object outLock = new Object();
    private volatile Socket sock;
    private volatile boolean stop;
    private InputStream pin;
    private DataInputStream in;
    private OutputStream out;
    private Thread thread;
    private int fbW, fbH;

    public VncClient(String host, int port, Sink sink) {
        this.host = host;
        this.port = port;
        this.sink = sink;
    }

    public void start() {
        stop = false;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                runLoop();
            }
        }, "vnc-client");
        thread.start();
    }

    public void stop() {
        stop = true;
        Socket s = sock;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    public void sendKey(int keysym, boolean down) {
        synchronized (outLock) {
            try {
                out.write(4);
                out.write(down ? 1 : 0);
                out.write(0);
                out.write(0);
                out.write((keysym >>> 24) & 0xFF);
                out.write((keysym >>> 16) & 0xFF);
                out.write((keysym >>> 8) & 0xFF);
                out.write(keysym & 0xFF);
                out.flush();
            } catch (IOException ignored) {
            }
        }
    }

    public void sendPointer(int mask, int x, int y) {
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (x > 65535) x = 65535;
        if (y > 65535) y = 65535;
        synchronized (outLock) {
            try {
                out.write(5);
                out.write(mask & 0xFF);
                out.write((x >>> 8) & 0xFF);
                out.write(x & 0xFF);
                out.write((y >>> 8) & 0xFF);
                out.write(y & 0xFF);
                out.flush();
            } catch (IOException ignored) {
            }
        }
    }

    // ---------------- 协议 ----------------

    private void runLoop() {
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress(host, port), 4000);
            sock.setTcpNoDelay(true);
            InputStream is = sock.getInputStream();
            java.io.PushbackInputStream pb = new java.io.PushbackInputStream(new BufferedInputStream(is, 1 << 18), 8);
            pin = pb;
            in = new DataInputStream(pb);
            out = sock.getOutputStream();

            byte[] ver = new byte[12];
            in.readFully(ver);
            String vs = new String(ver, "ISO-8859-1");
            if (!vs.startsWith("RFB ")) throw new IOException("不是 RFB 服务: " + vs.trim());
            writeAscii("RFB 003.008\n");

            int n = in.readUnsignedByte();
            if (n == 0) {
                int rl = in.readInt();
                byte[] rb = new byte[Math.max(0, rl)];
                in.readFully(rb);
                throw new IOException("服务端拒绝: " + new String(rb, "UTF-8"));
            }
            byte[] types = new byte[n];
            in.readFully(types);
            boolean hasNone = false;
            for (byte t : types) if (t == 1) hasNone = true;
            if (!hasNone) throw new IOException("服务端不支持 None 认证");
            out.write(1);
            out.flush();
            // RFB 3.8 None 认证：多数服务端（含 QEMU）会发 SecurityResult=0，
            // 个别不发。读 4 字节，全 0 视为 SecurityResult，否则回退。
            byte[] maybe = new byte[4];
            in.readFully(maybe);
            if (!(maybe[0] == 0 && maybe[1] == 0 && maybe[2] == 0 && maybe[3] == 0)) {
                if (!(pin instanceof java.io.PushbackInputStream)) {
                    throw new IOException("内部流错误");
                }
                ((java.io.PushbackInputStream) pin).unread(maybe);
            }
            out.write(1); // ClientInit: shared
            out.flush();

            int w = in.readUnsignedShort(), h = in.readUnsignedShort();
            in.readUnsignedShort(); // bpp
            in.readUnsignedShort(); // depth
            in.readUnsignedByte();  // big-endian
            in.readUnsignedByte();  // true-color
            in.readUnsignedShort(); in.readUnsignedShort(); in.readUnsignedShort(); // max
            in.readUnsignedByte(); in.readUnsignedByte(); in.readUnsignedByte();    // shifts
            in.skipBytes(3);
            int nl = in.readInt();
            byte[] nb = new byte[Math.max(0, nl)];
            in.readFully(nb);
            String desktop = new String(nb, "UTF-8");

            // SetPixelFormat: 32bpp depth24 LE true-color R16 G8 B0
            byte[] spf = new byte[20];
            spf[0] = 0; spf[4] = 32; spf[5] = 24; spf[6] = 0; spf[7] = 1;
            for (int i = 8; i <= 13; i++) spf[i] = (byte) 255;
            spf[14] = 16; spf[15] = 8; spf[16] = 0;
            out.write(spf);
            // SetEncodings: NewFBSize / hextile / raw / LastRect
            out.write(2);
            out.write(0);
            out.write(0);
            out.write(4);
            writeI32(-223);
            writeI32(5);
            writeI32(0);
            writeI32(-239);
            out.flush();

            fbW = w;
            fbH = h;
            sink.vncConnected(desktop, w, h);
            sink.vncInitFb(w, h);
            sendFbur(true);

            while (!stop) {
                int msg = in.readUnsignedByte();
                switch (msg) {
                    case 0:
                        handleUpdate();
                        break;
                    case 1: // SetColourMapEntries
                        in.readUnsignedByte();
                        in.readUnsignedShort();
                        int cnt = in.readUnsignedShort();
                        skip(6L * cnt);
                        break;
                    case 2: // Bell
                        break;
                    case 3: // ServerCutText
                        in.skipBytes(3);
                        int len = in.readInt();
                        if (len > 0) skip(len);
                        break;
                    default:
                        throw new IOException("未知消息类型 " + msg);
                }
            }
        } catch (Exception e) {
            if (!stop) sink.vncError("VNC: " + e.getMessage());
        }
    }

    private void handleUpdate() throws IOException {
        in.readUnsignedByte();
        int rects = in.readUnsignedShort();
        for (int i = 0; i < rects; i++) {
            int rx = in.readUnsignedShort(), ry = in.readUnsignedShort();
            int rw = in.readUnsignedShort(), rh = in.readUnsignedShort();
            int enc = in.readInt();
            if (enc == -223) { // NewFBSize
                fbW = rw;
                fbH = rh;
                sink.vncInitFb(rw, rh);
                sendFbur(true);
                return;
            }
            if (enc == -239) break; // LastRect
            if (enc == 0) decodeRaw(rx, ry, rw, rh);
            else if (enc == 5) decodeHextile(rx, ry, rw, rh);
            else throw new IOException("不支持的编码 " + enc);
            sink.vncUpdate(rx, ry, rw, rh);
        }
        sendFbur(true);
    }

    private void decodeRaw(int x, int y, int w, int h) throws IOException {
        int[] pix = sink.vncPix();
        byte[] row = new byte[w * 4];
        for (int j = 0; j < h; j++) {
            in.readFully(row);
            int base = (y + j) * fbW + x;
            for (int i = 0, k = 0; i < w; i++, k += 4) {
                pix[base + i] = 0xFF000000 | ((row[k + 2] & 0xFF) << 16) | ((row[k + 1] & 0xFF) << 8) | (row[k] & 0xFF);
            }
        }
    }

    private void decodeHextile(int x, int y, int w, int h) throws IOException {
        int[] pix = sink.vncPix();
        for (int ty = 0; ty < h; ty += 16) {
            int th = Math.min(16, h - ty);
            for (int tx = 0; tx < w; tx += 16) {
                int tw = Math.min(16, w - tx);
                int sub = in.readUnsignedByte();
                int gx = x + tx, gy = y + ty;
                if ((sub & 1) != 0) { // RawSpec
                    byte[] row = new byte[tw * 4];
                    for (int j = 0; j < th; j++) {
                        in.readFully(row);
                        int base = (gy + j) * fbW + gx;
                        for (int i = 0, k = 0; i < tw; i++, k += 4) {
                            pix[base + i] = 0xFF000000 | ((row[k + 2] & 0xFF) << 16) | ((row[k + 1] & 0xFF) << 8) | (row[k] & 0xFF);
                        }
                    }
                    continue;
                }
                int bg = 0xFF000000;
                if ((sub & 2) != 0) bg = 0xFF000000 | readPixLE();
                for (int j = 0; j < th; j++) {
                    int base = (gy + j) * fbW + gx;
                    java.util.Arrays.fill(pix, base, base + tw, bg);
                }
                int fg = 0;
                if ((sub & 4) != 0) fg = 0xFF000000 | readPixLE();
                if ((sub & 8) != 0) { // AnySubrects
                    int n = in.readUnsignedByte();
                    boolean colored = (sub & 16) != 0;
                    for (int s = 0; s < n; s++) {
                        int color = colored ? 0xFF000000 | readPixLE() : fg;
                        int xy = in.readUnsignedByte();
                        int wh = in.readUnsignedByte();
                        int sx = (xy >>> 4) & 0xF, sy = xy & 0xF;
                        int sw = ((wh >>> 4) & 0xF) + 1, sh = (wh & 0xF) + 1;
                        if (sx + sw > tw) sw = tw - sx;
                        if (sy + sh > th) sh = th - sy;
                        for (int j = sy; j < sy + sh; j++) {
                            int base = (gy + j) * fbW + gx + sx;
                            java.util.Arrays.fill(pix, base, base + sw, color);
                        }
                    }
                }
            }
        }
    }

    private int readPixLE() throws IOException {
        int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte(), b2 = in.readUnsignedByte();
        in.readUnsignedByte(); // padding
        return (b2 << 16) | (b1 << 8) | b0;
    }

    private void sendFbur(boolean incremental) {
        synchronized (outLock) {
            try {
                out.write(3);
                out.write(incremental ? 1 : 0);
                out.write(0);
                out.write(0);
                out.write((fbW >>> 8) & 0xFF);
                out.write(fbW & 0xFF);
                out.write((fbH >>> 8) & 0xFF);
                out.write(fbH & 0xFF);
                out.flush();
            } catch (IOException ignored) {
            }
        }
    }

    private void writeAscii(String s) throws IOException {
        out.write(s.getBytes("ISO-8859-1"));
        out.flush();
    }

    private void writeI32(int v) throws IOException {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private void skip(long n) throws IOException {
        byte[] buf = new byte[8192];
        while (n > 0 && !stop) {
            long r = in.skip(n);
            if (r <= 0) {
                int k = in.read(buf, 0, (int) Math.min(buf.length, n));
                if (k < 0) throw new IOException("连接关闭");
                r = k;
            }
            n -= r;
        }
    }
}
