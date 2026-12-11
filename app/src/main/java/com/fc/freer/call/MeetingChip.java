package com.fc.freer.call;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fc.freer.R;

/**
 * The running meeting, minimized: a small chip over every screen of the app
 * but the meeting's own. It shows how long the meeting has run, whether
 * anyone is speaking, and my microphone, which it can switch. A tap on the
 * chip opens the meeting; it can be dragged out of the way, and stays where
 * it was put from screen to screen.
 *
 * Drawn inside each activity's content view, so it needs no permission to
 * draw over other apps, and goes away with the app.
 */
public final class MeetingChip {

    private static final String TAG = "meeting_chip";
    private static final int SPEAKING = Color.parseColor("#2E7D32");
    private static final int MUTED = Color.parseColor("#C62828");

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static MeetingManager meetings;
    private static Activity current;
    /** Where the chip was dragged to, kept across screens. */
    private static float dragX, dragY;
    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };

    private MeetingChip() {
    }

    public static void install(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                // Fetched on the first screen, not at install: Application.onCreate also runs in
                // the voice process, which must not start a MeetingManager of its own.
                if (meetings == null) {
                    meetings = MeetingManager.getInstance(app);
                    meetings.addListener(() -> main.post(MeetingChip::refresh));
                }
                current = a;
                refresh();
            }
            @Override public void onActivityPaused(Activity a) {
                if (current == a) {
                    current = null;
                    main.removeCallbacks(tick);
                }
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    /** Show, update or remove the chip on the screen in front. */
    static void refresh() {
        main.removeCallbacks(tick);
        Activity a = current;
        if (a == null || meetings == null) return;
        ViewGroup root = a.findViewById(android.R.id.content);
        if (root == null) return;
        View chip = root.findViewWithTag(TAG);
        // The meeting's own screen and a call's show it already; nothing to minimize when no meeting runs.
        boolean show = meetings.isActive() && !(a instanceof MeetingActivity) && !(a instanceof CallActivity);
        if (!show) {
            if (chip != null) root.removeView(chip);
            return;
        }
        if (chip == null) {
            chip = create(a);
            root.addView(chip);
        }
        bind(a, chip);
        main.postDelayed(tick, 1_000);
    }

    private static int dp(Activity a, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics()));
    }

    private static View create(Activity a) {
        LinearLayout chip = new LinearLayout(a);
        chip.setTag(TAG);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(a, 14), dp(a, 8), dp(a, 8), dp(a, 8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(a, 24));
        bg.setColor(a.getColor(R.color.background));
        bg.setStroke(dp(a, 1), Color.parseColor("#33888888"));
        chip.setBackground(bg);
        chip.setElevation(dp(a, 6));

        TextView clock = new TextView(a);
        clock.setId(R.id.meetingChipClock);
        clock.setTextColor(a.getColor(R.color.text));
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        clock.setTypeface(Typeface.MONOSPACE);
        clock.setCompoundDrawablePadding(dp(a, 6));
        chip.addView(clock);

        ImageView mic = new ImageView(a);
        mic.setId(R.id.meetingChipMic);
        int pad = dp(a, 8);
        mic.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40));
        micLp.setMarginStart(dp(a, 6));
        chip.addView(mic, micLp);
        mic.setOnClickListener(v -> {
            MeetingView s = meetings.session();
            meetings.setMuted(s == null || !s.isMuted());
            refresh();
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(dp(a, 16), dp(a, 16), dp(a, 16), dp(a, 96));
        chip.setLayoutParams(lp);
        chip.setTranslationX(dragX);
        chip.setTranslationY(dragY);
        chip.setContentDescription(a.getString(R.string.meeting_chip_open));

        // A tap opens the meeting; a drag moves the chip.
        int slop = ViewConfiguration.get(a).getScaledTouchSlop();
        chip.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, startX, startY;
            boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = v.getTranslationX();
                        startY = v.getTranslationY();
                        dragging = false;
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                        if (!dragging && Math.hypot(dx, dy) > slop) dragging = true;
                        if (dragging) {
                            v.setTranslationX(startX + dx);
                            v.setTranslationY(startY + dy);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        if (dragging) {
                            dragX = v.getTranslationX();
                            dragY = v.getTranslationY();
                        } else {
                            v.performClick();
                        }
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        });
        chip.setOnClickListener(v -> {
            Intent open = new Intent(a, MeetingActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            a.startActivity(open);
        });
        return chip;
    }

    private static void bind(Activity a, View chip) {
        MeetingView s = meetings.session();
        TextView clock = chip.findViewById(R.id.meetingChipClock);
        long since = s == null ? -1 : s.joinedAtMs();
        boolean live = meetings.phase() == MeetingManager.Phase.IN_MEETING && since > 0;
        clock.setText(live ? CallActivity.duration(System.currentTimeMillis() - since)
                : a.getString(R.string.meeting_connecting));
        boolean talking = s != null && !s.speaking().isEmpty();
        clock.setCompoundDrawablesRelativeWithIntrinsicBounds(talking ? R.drawable.ic_mic : R.drawable.ic_people, 0, 0, 0);
        clock.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(
                talking ? SPEAKING : a.getColor(R.color.field_name)));

        ImageView mic = chip.findViewById(R.id.meetingChipMic);
        boolean muted = s != null && s.isMuted();
        mic.setImageResource(muted ? R.drawable.ic_mic_off : R.drawable.ic_mic);
        mic.setImageTintList(android.content.res.ColorStateList.valueOf(muted ? MUTED : a.getColor(R.color.text)));
        // A locked mute is the host's to lift (§7.2).
        mic.setEnabled(s == null || !"locked".equals(s.mutedByHost()));
        mic.setContentDescription(a.getString(muted ? R.string.meeting_action_unmute : R.string.meeting_action_mute));
    }
}
