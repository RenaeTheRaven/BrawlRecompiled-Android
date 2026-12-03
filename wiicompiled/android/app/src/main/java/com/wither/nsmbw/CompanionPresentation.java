package com.wither.nsmbw;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * The second screen of a dual-screen device (AYN Thor) while Brawl runs: a live match HUD (damage, stocks) and a
 * reference panel (the fighter's special moves, the controls). The window never takes focus, so touching it leaves
 * the controller on the game.
 */
final class CompanionPresentation extends Presentation {
    private final CompanionView view;

    CompanionPresentation(Context outer, Display display) {
        super(outer, display);
        view = new CompanionView(getContext());
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setCancelable(false);
        setContentView(view);
    }

    /**
     * From GameActivity's poll: {frames left (-1 = no limit), frames elapsed, time limit} then
     * {playerNo, ftKind, stocks, damage x10, entry, isCpu} per fighter; empty when no match runs.
     */
    void update(int[] hud) {
        view.setHud(hud);
    }

    private static final class CompanionView extends View {
        private static final int BG = 0xFF14161C, CARD = 0xFF232733, PANEL = 0xFF1B1E26, MUTED = 0xFF8A90A0;
        private static final int[] PORT_COLORS = {0xFFE8443A, 0xFF3A7BE8, 0xFFE8C53A, 0xFF3AB55A,
                                                  0xFFE8843A, 0xFF3AC8E8, 0xFFB45AE8, 0xFFE85AB4};

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        private static final int HEAD = 3, ROW = 6;
        private int[] hud = new int[0];
        private boolean controlsTab;
        private int fighterIndex = 0;       // into BrawlData.roster(), for the Moves tab
        private boolean pickedByHand;       // a tap chose the fighter: a new match doesn't override it
        private boolean wasInMatch;

        // Hit areas, set while drawing
        private final RectF[] cardRects = {new RectF(), new RectF(), new RectF(), new RectF()};
        private final int[] cardKinds = new int[4];
        private int cardCount;
        private final RectF movesTab = new RectF(), controlsTabRect = new RectF();
        private final RectF prevArrow = new RectF(), nextArrow = new RectF();

        CompanionView(Context context) {
            super(context);
            text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        }

        void setHud(int[] next) {
            if (next == null) next = new int[0];
            final boolean inMatch = next.length >= HEAD + ROW;
            // A new match: show the first human-port fighter's moves, unless a fighter was picked by hand.
            if (inMatch && !wasInMatch && !pickedByHand) {
                int best = -1, bestPort = 99;
                for (int i = HEAD; i + ROW <= next.length; i += ROW) {
                    final int rank = next[i] + (next[i + 5] != 0 ? 10 : 0);  // humans before CPUs
                    if (rank < bestPort) { bestPort = rank; best = next[i + 1]; }
                }
                final int idx = BrawlData.indexOfKind(best);
                if (idx >= 0) fighterIndex = idx;
            }
            if (!inMatch) pickedByHand = false;
            wasInMatch = inMatch;
            if (!java.util.Arrays.equals(hud, next)) {
                hud = next;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            final float w = getWidth(), h = getHeight();
            c.drawColor(BG);
            final float pad = w * 0.025f;
            final float hudBottom = h * 0.42f;
            drawHud(c, pad, pad, w - pad, hudBottom);

            // Tabs
            final float tabTop = hudBottom + pad, tabBottom = tabTop + h * 0.08f;
            movesTab.set(pad, tabTop, w / 2 - pad / 2, tabBottom);
            controlsTabRect.set(w / 2 + pad / 2, tabTop, w - pad, tabBottom);
            drawTab(c, movesTab, "Moves", !controlsTab);
            drawTab(c, controlsTabRect, "Controls", controlsTab);

            rect.set(pad, tabBottom + pad * 0.6f, w - pad, h - pad);
            fill.setColor(PANEL);
            c.drawRoundRect(rect, 24, 24, fill);
            if (controlsTab) drawControls(c, rect); else drawMoves(c, rect);
        }

        private void drawHud(Canvas c, float l, float t, float r, float b) {
            cardCount = 0;
            final int n = hud.length >= HEAD ? (hud.length - HEAD) / ROW : 0;
            if (n == 0) {
                rect.set(l, t, r, b);
                fill.setColor(PANEL);
                c.drawRoundRect(rect, 24, 24, fill);
                text.setTextAlign(Paint.Align.CENTER);
                text.setColor(Color.WHITE);
                text.setTextSize((b - t) * 0.16f);
                c.drawText("No match running", (l + r) / 2, (t + b) / 2, text);
                text.setColor(MUTED);
                text.setTextSize((b - t) * 0.09f);
                c.drawText("Damage and stocks appear here during a fight", (l + r) / 2, (t + b) / 2 + (b - t) * 0.17f, text);
                return;
            }
            // Match clock above the cards: time left like the game's (m:ss.cc), or time played when there is no limit
            final int left = hud[0], elapsed = hud[1];
            if (left >= 0 || elapsed >= 0) {
                final boolean countdown = left >= 0;
                final int frames = countdown ? left : elapsed;
                final int cs = frames * 100 / 60;
                final String clock = String.format(java.util.Locale.US, "%d:%02d.%02d", cs / 6000, (cs / 100) % 60, cs % 100);
                final float clockH = (b - t) * 0.2f;
                text.setTextAlign(Paint.Align.CENTER);
                text.setColor(countdown && frames < 10 * 60 ? 0xFFFF4A3A : Color.WHITE);
                text.setTextSize(clockH * 0.78f);
                c.drawText(clock, (l + r) / 2, t + clockH * 0.75f, text);
                if (!countdown) {  // no time limit: say it is time played, not time left
                    final float x = (l + r) / 2 + text.measureText(clock) / 2 + clockH * 0.15f;
                    text.setColor(MUTED);
                    text.setTextSize(clockH * 0.32f);
                    text.setTextAlign(Paint.Align.LEFT);
                    c.drawText("played", x, t + clockH * 0.72f, text);
                }
                t += clockH + (b - t) * 0.03f;
            }
            final int shown = Math.min(n, 4);
            final float gap = (r - l) * 0.02f;
            final float cw = ((r - l) - gap * (shown - 1)) / shown;
            for (int i = 0; i < shown; i++) {
                final int o = HEAD + i * ROW;
                final int port = hud[o], kind = hud[o + 1], stocks = hud[o + 2], dmg10 = hud[o + 3];
                final boolean cpu = hud[o + 5] != 0;
                final float cl = l + i * (cw + gap);
                rect.set(cl, t, cl + cw, b);
                cardRects[i].set(rect);
                cardKinds[i] = kind;
                cardCount++;
                fill.setColor(CARD);
                c.drawRoundRect(rect, 24, 24, fill);
                final int portColor = cpu ? 0xFF8A90A0 : PORT_COLORS[port & 7];
                // Port stripe
                fill.setColor(portColor);
                rect.set(cl, t, cl + cw, t + (b - t) * 0.06f);
                c.drawRoundRect(rect, 24, 24, fill);
                rect.set(cl, t + (b - t) * 0.03f, cl + cw, t + (b - t) * 0.06f);
                c.drawRect(rect, fill);

                final float cx = cl + cw / 2;
                text.setTextAlign(Paint.Align.CENTER);
                text.setColor(portColor);
                text.setTextSize((b - t) * 0.11f);
                c.drawText(cpu ? "CPU" : "P" + (port + 1), cx, t + (b - t) * 0.21f, text);
                text.setColor(Color.WHITE);
                fitText(BrawlData.nameOf(kind), cw * 0.9f, (b - t) * 0.09f);
                c.drawText(BrawlData.nameOf(kind), cx, t + (b - t) * 0.33f, text);

                // Damage, coloured like the game's: white, then yellow, orange, red as it climbs
                text.setColor(damageColor(dmg10 / 10f));
                fitText(dmg10 / 10 + "%", cw * 0.92f, (b - t) * 0.34f);
                c.drawText(dmg10 / 10 + "%", cx, t + (b - t) * 0.70f, text);

                // Stocks
                if (stocks > 0) {
                    final float rr = Math.min((b - t) * 0.045f, cw / (Math.min(stocks, 6) * 2.8f));
                    final int dots = Math.min(stocks, 6);
                    final float total = dots * rr * 2 + (dots - 1) * rr * 0.7f;
                    float x = cx - total / 2 + rr;
                    final float y = t + (b - t) * 0.86f;
                    fill.setColor(portColor);
                    for (int s = 0; s < dots; s++) {
                        c.drawCircle(x, y, rr, fill);
                        x += rr * 2.7f;
                    }
                    if (stocks > 6) {
                        text.setColor(Color.WHITE);
                        text.setTextSize(rr * 2.2f);
                        c.drawText("×" + stocks, cx, y + rr * 3.2f, text);
                    }
                }
            }
        }

        private void drawTab(Canvas c, RectF r, String label, boolean active) {
            fill.setColor(active ? 0xFF3A4256 : PANEL);
            c.drawRoundRect(r, 20, 20, fill);
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(active ? Color.WHITE : MUTED);
            text.setTextSize(r.height() * 0.45f);
            c.drawText(label, r.centerX(), r.centerY() + r.height() * 0.16f, text);
        }

        private void drawMoves(Canvas c, RectF area) {
            final BrawlData.Fighter[] all = BrawlData.roster();
            if (fighterIndex >= all.length) fighterIndex = 0;
            final BrawlData.Fighter f = all[fighterIndex];
            final float rowH = area.height() / 7f;
            // Header: ◀ name ▶
            final float hy = area.top + rowH * 0.5f;
            prevArrow.set(area.left, area.top, area.left + rowH * 1.6f, area.top + rowH);
            nextArrow.set(area.right - rowH * 1.6f, area.top, area.right, area.top + rowH);
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(MUTED);
            text.setTextSize(rowH * 0.6f);
            c.drawText("◀", prevArrow.centerX(), hy + rowH * 0.2f, text);
            c.drawText("▶", nextArrow.centerX(), hy + rowH * 0.2f, text);
            text.setColor(Color.WHITE);
            fitText(f.name, area.width() - rowH * 3.4f, rowH * 0.6f);
            c.drawText(f.name, area.centerX(), hy + rowH * 0.2f, text);

            if (f.moves.length == 0) {  // a mod's fighter: the mod has its own moves, not listed here
                text.setTextAlign(Paint.Align.CENTER);
                text.setColor(MUTED);
                final String note = "A fighter added by the mod: its moves aren't listed here";
                fitText(note, area.width() * 0.9f, rowH * 0.42f);
                c.drawText(note, area.centerX(), area.top + rowH * 2.5f, text);
                return;
            }
            for (int i = 0; i < f.moves.length; i++) {
                final float y = area.top + rowH * (1.5f + i * 1.08f) + rowH * 0.18f;
                text.setTextAlign(Paint.Align.LEFT);
                text.setColor(i == 4 ? 0xFFE8C53A : 0xFF8FB4FF);
                text.setTextSize(rowH * 0.42f);
                c.drawText(BrawlData.MOVE_LABELS[i], area.left + area.width() * 0.05f, y, text);
                text.setColor(Color.WHITE);
                fitText(f.moves[i], area.width() * 0.6f, rowH * 0.48f);
                c.drawText(f.moves[i], area.left + area.width() * 0.35f, y, text);
            }
        }

        private void drawControls(Canvas c, RectF area) {
            final String[][] rows = BrawlData.CONTROLS;
            final float rowH = area.height() / (rows.length + 0.6f);
            for (int i = 0; i < rows.length; i++) {
                final float y = area.top + rowH * (i + 0.85f);
                text.setTextAlign(Paint.Align.LEFT);
                text.setColor(0xFF8FB4FF);
                fitText(rows[i][0], area.width() * 0.28f, rowH * 0.5f);
                c.drawText(rows[i][0], area.left + area.width() * 0.03f, y, text);
                text.setColor(Color.WHITE);
                fitText(rows[i][1], area.width() * 0.66f, rowH * 0.45f);
                c.drawText(rows[i][1], area.left + area.width() * 0.32f, y, text);
            }
        }

        /** Sets the text size to at most max, smaller if the text would be wider than width. */
        private void fitText(String s, float width, float max) {
            text.setTextSize(max);
            final float m = text.measureText(s);
            if (m > width) text.setTextSize(max * width / m);
        }

        private static int damageColor(float d) {
            if (d < 30) return Color.WHITE;
            if (d < 70) return 0xFFFFE36B;
            if (d < 110) return 0xFFFF9A3C;
            if (d < 150) return 0xFFFF4A3A;
            return 0xFFC0201A;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
            final float x = e.getX(), y = e.getY();
            if (movesTab.contains(x, y)) { controlsTab = false; invalidate(); return true; }
            if (controlsTabRect.contains(x, y)) { controlsTab = true; invalidate(); return true; }
            for (int i = 0; i < cardCount; i++) {
                if (cardRects[i].contains(x, y)) {
                    final int idx = BrawlData.indexOfKind(cardKinds[i]);
                    if (idx >= 0) { fighterIndex = idx; pickedByHand = true; controlsTab = false; invalidate(); }
                    return true;
                }
            }
            if (!controlsTab) {
                final int n = BrawlData.roster().length;
                if (prevArrow.contains(x, y)) { fighterIndex = (fighterIndex + n - 1) % n; pickedByHand = true; invalidate(); }
                else if (nextArrow.contains(x, y)) { fighterIndex = (fighterIndex + 1) % n; pickedByHand = true; invalidate(); }
            }
            return true;
        }
    }
}
