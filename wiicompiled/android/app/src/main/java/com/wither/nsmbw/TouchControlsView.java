package com.wither.nsmbw;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

/**
 * The on-screen GameCube controller, for phones and tablets without one: the control stick under the left thumb,
 * A, B, X and Y under the right one with the C-stick beside them, L, Z and R along the top, Start in the middle.
 *
 * <p>Every finger is tracked on its own:
 * <ul>
 * <li>The control stick is analog: how far the finger is from the stick's centre is how far it is pushed, so
 * walking, tilts and smashes all work. A finger that lands anywhere in the lower left (off the stick) moves the
 * stick there and starts from neutral.</li>
 * <li>Over the buttons, whatever is under the finger is pressed, so a thumb can roll from B onto A, pass through
 * the gaps and pick up the next button.</li>
 * <li>The C-stick is a flick: the direction from its centre, pushed all the way.</li>
 * <li>A touch on none of the controls goes through to the game (its settings window), and the menu button opens
 * the Back menu only when a press both starts and ends on it.</li>
 * </ul>
 */
final class TouchControlsView extends View {
    /** GameCube pad bits (dolphin/pad.h PAD_BUTTON_* and PAD_TRIGGER_*). */
    static final int Z = 0x0010, R = 0x0020, L = 0x0040;
    static final int A = 0x0100, B = 0x0200, X = 0x0400, Y = 0x0800, START = 0x1000;
    private static final int MENU = 0x10000;  // local: opens the Back menu, never sent to the game

    private static final int MODE_BUTTONS = 1;  // the finger presses whatever button it is over
    private static final int MODE_STICK = 2;    // the finger drives the control stick until lifted
    private static final int MODE_CSTICK = 3;   // the finger flicks the C-stick until lifted
    private static final int MODE_MENU = 4;     // the press started on the menu button

    interface Listener {
        /** Sticks are -100..100, up positive. */
        void onPadInput(int buttons, int stickX, int stickY, int cStickX, int cStickY);
        void onMenu();
        /** A tap on the game while its tap-driven menus are up (menu mode), as fractions of the view. */
        void onTap(float x, float y);
    }

    private static final class Button {
        final int bit;
        final String label;
        final int color;
        final float reach;  // hit radius as a multiple of the drawn radius
        float x, y, r;
        Button(int bit, String label, int color, float reach) {
            this.bit = bit; this.label = label; this.color = color; this.reach = reach;
        }
        boolean hit(float px, float py) {
            final float dx = px - x, dy = py - y, radius = r * reach;
            return dx * dx + dy * dy <= radius * radius;
        }
    }

    private static final int GREEN = Color.rgb(60, 200, 140), RED = Color.rgb(230, 70, 70), GREY = Color.rgb(235, 235, 235);
    private final Button[] buttons = {
        new Button(A, "A", GREEN, 1.25f), new Button(B, "B", RED, 1.3f), new Button(X, "X", GREY, 1.3f),
        new Button(Y, "Y", GREY, 1.3f), new Button(L, "L", GREY, 1.3f), new Button(R, "R", GREY, 1.3f),
        new Button(Z, "Z", Color.rgb(150, 110, 230), 1.3f), new Button(START, "START", GREY, 1.3f),
        new Button(MENU, "≡", GREY, 1.3f),
    };

    // The control stick: its resting place, and where it is while a finger holds it (moved to where the finger
    // landed when that was off the stick).
    private float stickHomeX, stickHomeY, stickR;
    private float stickX, stickY;
    private float knobX, knobY;  // -1..1, up negative (screen space)
    private int stickPointer = -1;
    // The C-stick.
    private float cX, cY, cR;
    private float cKnobX, cKnobY;
    private int cPointer = -1;

    private final SparseIntArray pointerModes = new SparseIntArray();  // pointer id -> MODE_*
    private final SparseIntArray pointerBits = new SparseIntArray();   // pointer id -> bits it holds
    private final SparseArray<float[]> tapStarts = new SparseArray<>();
    private final android.util.SparseLongArray tapTimes = new android.util.SparseLongArray();
    private int held;
    private int sentButtons = -1, sentSX, sentSY, sentCX, sentCY;
    private Listener listener;
    private float opacity = 0.6f;
    private boolean controlsVisible = true;
    private boolean menuMode;  // a tap-driven menu or the game's settings window is up: no controls
    private boolean haptics = true;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    TouchControlsView(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        setFocusable(false);
    }

    void setListener(Listener listener) { this.listener = listener; }

    void setOpacity(float opacity) { this.opacity = opacity; invalidate(); }

    void setHaptics(boolean haptics) { this.haptics = haptics; }

    /**
     * Whether the controller is shown at all: the Touch controls setting, whether a gamepad is connected, and
     * whether the game's settings window has the screen. Hidden, the view draws nothing and takes no touches.
     */
    void setControlsVisible(boolean visible) {
        if (controlsVisible == visible) return;
        controlsVisible = visible;
        release();
        invalidate();
    }

    boolean controlsVisible() { return controlsVisible; }

    /** Menu mode: the controls hide and taps go to the game (its LAN menus, its settings window). */
    void setMenuMode(boolean on) {
        if (menuMode == on) return;
        menuMode = on;
        release();
        invalidate();
    }

    private boolean showsControls() { return controlsVisible && !menuMode; }

    /** Lets go of everything, e.g. when the app loses focus or a menu opens. */
    void release() {
        pointerModes.clear();
        pointerBits.clear();
        stickPointer = -1;
        cPointer = -1;
        knobX = knobY = cKnobX = cKnobY = 0;
        stickX = stickHomeX;
        stickY = stickHomeY;
        update(0);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutControls(w, h);
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        layoutControls(getWidth(), getHeight());
        return super.onApplyWindowInsets(insets);
    }

    private void layoutControls(int w, int h) {
        if (w == 0 || h == 0) return;
        // Keep the thumbs' controls clear of a camera cutout on either short edge.
        float left = 0, right = 0;
        final WindowInsets insets = getRootWindowInsets();
        if (insets != null && insets.getDisplayCutout() != null) {
            left = insets.getDisplayCutout().getSafeInsetLeft();
            right = insets.getDisplayCutout().getSafeInsetRight();
        }
        final float u = Math.min(h, w * 0.5f);  // everything scales with the short side
        stickR = 0.17f * u;
        stickHomeX = left + 0.10f * u + stickR;
        stickHomeY = h - 0.10f * u - stickR;
        stickX = stickHomeX;
        stickY = stickHomeY;
        final float ax = w - right - 0.27f * u, ay = h - 0.30f * u;
        place(A, ax, ay, 0.105f * u);
        place(B, ax - 0.19f * u, ay + 0.14f * u, 0.07f * u);
        place(X, ax + 0.18f * u, ay - 0.03f * u, 0.07f * u);
        place(Y, ax - 0.03f * u, ay - 0.19f * u, 0.07f * u);
        cR = 0.075f * u;
        cX = ax - 0.42f * u;
        cY = h - 0.12f * u;
        place(L, left + 0.12f * u, 0.11f * u, 0.07f * u);
        place(R, w - right - 0.12f * u, 0.11f * u, 0.07f * u);
        place(Z, w - right - 0.31f * u, 0.11f * u, 0.06f * u);
        place(START, w / 2f, h - 0.08f * u, 0.055f * u);
        place(MENU, w / 2f, 0.07f * u, 0.045f * u);
        invalidate();
    }

    private void place(int bit, float x, float y, float r) {
        for (Button b : buttons) {
            if (b.bit == bit) { b.x = x; b.y = y; b.r = r; }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final int action = e.getActionMasked();
        // Hidden (a gamepad is connected, or the setting is off): every touch is the game's.
        if (!controlsVisible && pointerModes.size() == 0) return false;
        if (action == MotionEvent.ACTION_CANCEL) {
            release();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            final int i = e.getActionIndex();
            final int id = e.getPointerId(i);
            if (!press(id, e.getX(i), e.getY(i)) && action == MotionEvent.ACTION_DOWN) {
                // Not on a control: the touch is the game's (SDL's view underneath takes it).
                return false;
            }
            tapStarts.put(id, new float[] {e.getX(i), e.getY(i)});
            tapTimes.put(id, e.getEventTime());
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); ++i) {
                slide(e.getPointerId(i), e.getX(i), e.getY(i));
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            final int i = e.getActionIndex();
            lift(e, i);
        }
        int combined = 0;
        for (int i = 0; i < pointerBits.size(); ++i) {
            combined |= pointerBits.valueAt(i);
        }
        update(combined);
        return true;
    }

    private void lift(MotionEvent e, int i) {
        final int id = e.getPointerId(i);
        final int mode = pointerModes.get(id, 0);
        final boolean openMenu = mode == MODE_MENU && menuAt(e.getX(i), e.getY(i));
        final float[] start = tapStarts.get(id);
        if (menuMode && mode == MODE_BUTTONS && start != null && listener != null
                && Math.hypot(e.getX(i) - start[0], e.getY(i) - start[1]) < 0.06f * getHeight()
                && e.getEventTime() - tapTimes.get(id) < 800 && getWidth() > 0 && getHeight() > 0) {
            listener.onTap(e.getX(i) / getWidth(), e.getY(i) / getHeight());
        }
        if (id == stickPointer) {
            stickPointer = -1;
            knobX = knobY = 0;
            stickX = stickHomeX;
            stickY = stickHomeY;
        }
        if (id == cPointer) {
            cPointer = -1;
            cKnobX = cKnobY = 0;
        }
        tapStarts.remove(id);
        tapTimes.delete(id);
        pointerModes.delete(id);
        pointerBits.delete(id);
        if (openMenu && listener != null) listener.onMenu();
    }

    /** A finger lands: false if it is on none of the controls (the game gets it). */
    private boolean press(int id, float x, float y) {
        if (menuAt(x, y)) {
            pointerModes.put(id, MODE_MENU);
            pointerBits.put(id, MENU);
            return true;
        }
        if (menuMode) {
            pointerModes.put(id, MODE_BUTTONS);  // a tap for the game's tap-driven menu
            pointerBits.put(id, 0);
            return true;
        }
        if (!showsControls()) return false;
        final int under = buttonsAt(x, y);
        if (under != 0) {
            pointerModes.put(id, MODE_BUTTONS);
            pointerBits.put(id, under);
            return true;
        }
        if (cPointer < 0 && near(x, y, cX, cY, cR * 1.5f)) {
            cPointer = id;
            pointerModes.put(id, MODE_CSTICK);
            pointerBits.put(id, 0);
            flick(x, y);
            return true;
        }
        if (stickPointer < 0 && inStickZone(x, y)) {
            stickPointer = id;
            pointerModes.put(id, MODE_STICK);
            pointerBits.put(id, 0);
            if (!near(x, y, stickHomeX, stickHomeY, stickR)) {
                stickX = x;  // landed off the stick: it comes to the finger, at neutral
                stickY = y;
            }
            steer(x, y);
            return true;
        }
        return false;
    }

    private void slide(int id, float x, float y) {
        final int mode = pointerModes.get(id, 0);
        if (mode == MODE_STICK) {
            steer(x, y);
        } else if (mode == MODE_CSTICK) {
            flick(x, y);
        } else if (mode == MODE_BUTTONS && !menuMode) {
            pointerBits.put(id, buttonsAt(x, y));
        } else if (mode == MODE_MENU) {
            pointerBits.put(id, menuAt(x, y) ? MENU : 0);
        }
    }

    /** The lower left, clear of the top row: where a thumb going for the stick lands. */
    private boolean inStickZone(float x, float y) {
        return x < getWidth() * 0.42f && y > getHeight() * 0.3f;
    }

    private static boolean near(float x, float y, float cx, float cy, float r) {
        final float dx = x - cx, dy = y - cy;
        return dx * dx + dy * dy <= r * r;
    }

    private void steer(float x, float y) {
        float dx = (x - stickX) / stickR, dy = (y - stickY) / stickR;
        final float len = (float) Math.hypot(dx, dy);
        if (len > 1f) {
            dx /= len;
            dy /= len;
        }
        knobX = dx;
        knobY = dy;
    }

    private void flick(float x, float y) {
        final float dx = x - cX, dy = y - cY;
        final float len = (float) Math.hypot(dx, dy);
        if (len < cR * 0.3f) {
            cKnobX = cKnobY = 0;
        } else {
            cKnobX = dx / len;
            cKnobY = dy / len;
        }
    }

    private boolean menuAt(float x, float y) {
        for (Button b : buttons) {
            if (b.bit == MENU) return b.hit(x, y);
        }
        return false;
    }

    /** Every button under the point; never the menu. */
    private int buttonsAt(float x, float y) {
        if (!showsControls()) return 0;
        int bits = 0;
        for (Button b : buttons) {
            if (b.bit != MENU && b.hit(x, y)) bits |= b.bit;
        }
        return bits;
    }

    /** -1..1 to the pad's -100..100, with a small dead zone so a resting thumb is neutral. */
    private static int axis(float v) {
        final float dead = 0.12f;
        if (Math.abs(v) < dead) return 0;
        final float scaled = (Math.abs(v) - dead) / (1f - dead);
        return Math.round(Math.signum(v) * Math.min(1f, scaled) * 100f);
    }

    private void update(int bits) {
        final int pressed = bits & ~held & ~MENU;
        held = bits;
        if (pressed != 0 && haptics) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        final int buttonsOut = bits & 0xFFFF;
        final int sx = axis(knobX), sy = -axis(knobY), cx = axis(cKnobX), cy = -axis(cKnobY);
        if (buttonsOut != sentButtons || sx != sentSX || sy != sentSY || cx != sentCX || cy != sentCY) {
            sentButtons = buttonsOut;
            sentSX = sx;
            sentSY = sy;
            sentCX = cx;
            sentCY = cy;
            if (listener != null) listener.onPadInput(buttonsOut, sx, sy, cx, cy);
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!controlsVisible) return;
        final int base = Math.round(255 * opacity);
        if (showsControls()) {
            drawStick(canvas, base, stickX, stickY, stickR, knobX, knobY, stickPointer >= 0, "");
            drawStick(canvas, base, cX, cY, cR, cKnobX, cKnobY, cPointer >= 0, "C");
        }
        for (Button b : buttons) {
            if (!showsControls() && b.bit != MENU) continue;
            final boolean down = (held & b.bit) != 0;
            final int r = Color.red(b.color), g = Color.green(b.color), bl = Color.blue(b.color);
            fill.setColor(Color.argb(down ? base * 3 / 4 : base / 3, r, g, bl));
            canvas.drawCircle(b.x, b.y, b.r, fill);
            stroke.setStrokeWidth(Math.max(2f, b.r * 0.06f));
            stroke.setColor(Color.argb(base, r, g, bl));
            canvas.drawCircle(b.x, b.y, b.r, stroke);
            final int shade = down ? 30 : 255;
            text.setColor(Color.argb(Math.min(255, base + 60), shade, shade, shade));
            text.setTextSize(b.label.length() > 2 ? b.r * 0.42f : b.r * 0.9f);
            canvas.drawText(b.label, b.x, b.y - (text.descent() + text.ascent()) / 2, text);
        }
    }

    private void drawStick(Canvas canvas, int base, float x, float y, float r, float kx, float ky, boolean active,
                           String label) {
        fill.setColor(Color.argb(base / 4, 255, 255, 255));
        canvas.drawCircle(x, y, r, fill);
        stroke.setStrokeWidth(Math.max(2f, r * 0.04f));
        stroke.setColor(Color.argb(base, 255, 255, 255));
        canvas.drawCircle(x, y, r, stroke);
        final float knobR = r * 0.48f, travel = r - knobR * 0.5f;
        final float knobCx = x + kx * travel, knobCy = y + ky * travel;
        fill.setColor(Color.argb(active ? Math.min(255, base + 60) : base * 2 / 3,
                label.isEmpty() ? 235 : 250, label.isEmpty() ? 235 : 210, label.isEmpty() ? 235 : 60));
        canvas.drawCircle(knobCx, knobCy, knobR, fill);
        if (!label.isEmpty()) {
            text.setColor(Color.argb(Math.min(255, base + 60), 40, 40, 40));
            text.setTextSize(knobR * 1.1f);
            canvas.drawText(label, knobCx, knobCy - (text.descent() + text.ascent()) / 2, text);
        }
    }
}
