package com.example.openradiofm.ui.main;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.example.openradiofm.R;

import java.util.Date;
import java.util.List;

/**
 * Personal build: the Recent button's window: the last 30 songs the radio identified, newest
 * first, each with its cover, title, artist, station and time. The window stays the size of five
 * songs; the list scrolls up and down. Tap anywhere outside or Close to shut it.
 */
public final class RecentSongsDialog {
    private RecentSongsDialog() {}

    /** Rows shown at once, and one row's height: 64 dp cover + 6 dp above and below. */
    private static final int VISIBLE_ROWS = 5, ROW_DP = 76;

    public static void show(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        List<SongHistory.Entry> songs = SongHistory.list(activity);
        java.text.DateFormat clock = DateFormat.getTimeFormat(activity);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        root.setPadding(pad, pad, pad, dp(activity, 12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.rgb(28, 31, 36));
        bg.setCornerRadius(dp(activity, 18));
        bg.setStroke(dp(activity, 1), Color.argb(60, 255, 255, 255));
        root.setBackground(bg);

        TextView heading = text(activity, activity.getString(R.string.recent_songs), 24, Color.WHITE, true);
        heading.setPadding(0, 0, 0, dp(activity, 10));
        root.addView(heading);

        if (songs.isEmpty()) {
            TextView empty = text(activity, activity.getString(R.string.recent_songs_empty), 18, Color.rgb(170, 175, 182), false);
            empty.setSingleLine(false);
            empty.setPadding(0, dp(activity, 8), 0, dp(activity, 16));
            root.addView(empty);
        }
        // The songs scroll inside a window as tall as five of them (the size it always had).
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        for (SongHistory.Entry e : songs) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(activity, 6), 0, dp(activity, 6));

            ImageView cover = new ImageView(activity);
            int size = dp(activity, 64);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(size, size);
            clp.setMarginEnd(dp(activity, 16));
            cover.setLayoutParams(clp);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable coverBg = new GradientDrawable();
            coverBg.setColor(Color.rgb(44, 48, 55));
            coverBg.setCornerRadius(dp(activity, 10));
            cover.setBackground(coverBg);
            cover.setClipToOutline(true);
            if (!e.coverUrl.isEmpty()) {
                Glide.with(activity).load(SongHistory.thumb(e.coverUrl)).centerCrop().into(cover);
            } else {
                cover.setImageResource(R.drawable.ic_recent_songs);
                cover.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                cover.setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 16));
                cover.setAlpha(0.6f);
            }
            row.addView(cover);

            LinearLayout words = new LinearLayout(activity);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            words.addView(text(activity, e.title, 21, Color.WHITE, true));
            String under = e.station.isEmpty() ? e.artist : e.artist + "  ·  " + e.station;
            words.addView(text(activity, under, 17, Color.rgb(170, 175, 182), false));
            row.addView(words);

            TextView time = text(activity, e.at > 0 ? clock.format(new Date(e.at)) : "", 17, Color.rgb(170, 175, 182), false);
            time.setPadding(dp(activity, 12), 0, 0, 0);
            row.addView(time);
            list.addView(row);
        }
        if (!songs.isEmpty()) {
            android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
            scroll.setScrollbarFadingEnabled(false); // the bar stays visible: there is more below
            scroll.setVerticalScrollBarEnabled(songs.size() > VISIBLE_ROWS);
            scroll.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);
            scroll.addView(list);
            int rows = Math.min(songs.size(), VISIBLE_ROWS);
            scroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    rows * dp(activity, ROW_DP)));
            root.addView(scroll);
        }

        TextView close = text(activity, activity.getString(R.string.recent_songs_close), 20, Color.rgb(120, 170, 255), true);
        close.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        close.setPadding(dp(activity, 16), dp(activity, 14), dp(activity, 4), dp(activity, 6));
        root.addView(close);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(true);
        close.setOnClickListener(v -> dialog.dismiss());
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels * 7 / 10, dp(activity, 720));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static TextView text(Activity a, String s, int sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private static int dp(Activity a, int dp) {
        return Math.round(dp * a.getResources().getDisplayMetrics().density);
    }
}
