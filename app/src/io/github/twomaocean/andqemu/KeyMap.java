package io.github.twomaocean.andqemu;

import android.view.KeyEvent;

/** Android KeyCode / 字符 → X11 Keysym（RFB KeyEvent 用） */
public final class KeyMap {

    private KeyMap() {
    }

    public static int fromKeyCode(int kc, int meta) {
        switch (kc) {
            case KeyEvent.KEYCODE_ENTER: return 0xFF0D;
            case KeyEvent.KEYCODE_DEL: return 0xFF08;          // backspace
            case KeyEvent.KEYCODE_FORWARD_DEL: return 0xFFFF;  // delete
            case KeyEvent.KEYCODE_TAB: return 0xFF09;
            case KeyEvent.KEYCODE_ESCAPE: return 0xFF1B;
            case KeyEvent.KEYCODE_SPACE: return 0x20;
            case KeyEvent.KEYCODE_DPAD_UP: return 0xFF52;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 0xFF54;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 0xFF51;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 0xFF53;
            case KeyEvent.KEYCODE_MOVE_HOME:
            case KeyEvent.KEYCODE_HOME: return 0xFF50;
            case KeyEvent.KEYCODE_MOVE_END: return 0xFF57;
            case KeyEvent.KEYCODE_PAGE_UP: return 0xFF55;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 0xFF56;
            case KeyEvent.KEYCODE_INSERT: return 0xFF63;
            case KeyEvent.KEYCODE_F1: return 0xFFBE;
            case KeyEvent.KEYCODE_F2: return 0xFFBF;
            case KeyEvent.KEYCODE_F3: return 0xFFC0;
            case KeyEvent.KEYCODE_F4: return 0xFFC1;
            case KeyEvent.KEYCODE_F5: return 0xFFC2;
            case KeyEvent.KEYCODE_F6: return 0xFFC3;
            case KeyEvent.KEYCODE_F7: return 0xFFC4;
            case KeyEvent.KEYCODE_F8: return 0xFFC5;
            case KeyEvent.KEYCODE_F9: return 0xFFC6;
            case KeyEvent.KEYCODE_F10: return 0xFFC7;
            case KeyEvent.KEYCODE_F11: return 0xFFC8;
            case KeyEvent.KEYCODE_F12: return 0xFFC9;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 0xFFE1;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 0xFFE2;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 0xFFE3;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 0xFFE4;
            case KeyEvent.KEYCODE_CAPS_LOCK: return 0xFFE5;
            case KeyEvent.KEYCODE_ALT_LEFT: return 0xFFE9;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 0xFFEA;
            case KeyEvent.KEYCODE_META_LEFT:
            case KeyEvent.KEYCODE_META_RIGHT: return 0xFFEB;
            case KeyEvent.KEYCODE_NUM_LOCK: return 0xFF7F;
            case KeyEvent.KEYCODE_SCROLL_LOCK: return 0xFF14;
            case KeyEvent.KEYCODE_SYSRQ: return 0xFF61;
            case KeyEvent.KEYCODE_BREAK: return 0xFF13;
            case KeyEvent.KEYCODE_COMMA: return 0x2C;
            case KeyEvent.KEYCODE_PERIOD: return 0x2E;
            case KeyEvent.KEYCODE_MINUS: return 0x2D;
            case KeyEvent.KEYCODE_EQUALS: return 0x3D;
            case KeyEvent.KEYCODE_GRAVE: return 0x60;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 0x5B;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 0x5D;
            case KeyEvent.KEYCODE_BACKSLASH: return 0x5C;
            case KeyEvent.KEYCODE_SEMICOLON: return 0x3B;
            case KeyEvent.KEYCODE_APOSTROPHE: return 0x27;
            case KeyEvent.KEYCODE_SLASH: return 0x2F;
            default:
                // 字母/数字直接由 unicode 路径处理
                return -1;
        }
    }

    /** 可打印拉丁字符 → keysym（latin1 与 keysym 同值） */
    public static int fromChar(char ch) {
        if (ch == '\n' || ch == '\r') return 0xFF0D;
        if (ch == '\t') return 0xFF09;
        if (ch == '\b') return 0xFF08;
        if (ch == 0x1b) return 0xFF1B;
        if (ch >= 0x20 && ch <= 0xFF) return ch;
        return -1;
    }
}
