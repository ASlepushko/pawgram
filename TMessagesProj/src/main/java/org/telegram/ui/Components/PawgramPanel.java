package org.telegram.ui.Components;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;

public final class PawgramPanel {
    private static final int VIOLET = 0xff7c17be;
    private static final int LAVENDER = 0xffd0a6f1;

    private final AlertDialog dialog;
    private final TextView message;

    private PawgramPanel(Activity activity, CharSequence title, CharSequence number, CharSequence body,
            boolean waiting, CharSequence primary, Runnable confirmed, CharSequence secondary) {
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(24), dp(28), dp(24), dp(20));

        if (waiting) {
            LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(dp(96), dp(96));
            icon.bottomMargin = dp(15);
            content.addView(new WaitingIcon(activity), icon);
        }

        TextView heading = text(activity, title, 23, Theme.key_dialogTextBlack);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        content.addView(heading, row(0));

        if (number != null) {
            TextView phone = text(activity, number, 20, Theme.key_dialogTextBlack);
            phone.setTypeface(Typeface.DEFAULT_BOLD);
            phone.setPadding(dp(12), dp(13), dp(12), dp(13));
            phone.setBackground(round(18, Theme.getColor(Theme.key_windowBackgroundGray)));
            content.addView(phone, row(16));
        }

        message = text(activity, body, 15, Theme.key_dialogTextGray2);
        message.setLineSpacing(dp(2), 1f);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(message, row(10));

        dialog = new AlertDialog.Builder(activity).setView(content).create();
        if (primary != null) {
            TextView button = button(activity, primary, true);
            button.setOnClickListener(v -> {
                dialog.dismiss();
                if (confirmed != null) {
                    confirmed.run();
                }
            });
            content.addView(button, row(21));
        }
        if (secondary != null) {
            TextView button = button(activity, secondary, false);
            button.setOnClickListener(v -> dialog.dismiss());
            content.addView(button, row(primary == null ? 21 : 8));
        }
        dialog.show();
    }

    public static PawgramPanel show(Activity activity, CharSequence title, CharSequence number, CharSequence body,
            boolean waiting, CharSequence primary, Runnable confirmed, CharSequence secondary) {
        return new PawgramPanel(activity, title, number, body, waiting, primary, confirmed, secondary);
    }

    public void setMessage(CharSequence body) {
        if (!TextUtils.equals(message.getText(), body)) {
            message.setText(body);
        }
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void dismiss() {
        dialog.dismiss();
    }

    public void onDismiss(Runnable action) {
        dialog.setOnDismissListener(ignored -> action.run());
    }

    private static TextView text(Context context, CharSequence value, int size, int colorKey) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Theme.getColor(colorKey));
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private static TextView button(Context context, CharSequence label, boolean primary) {
        TextView view = text(context, label, 15, Theme.key_dialogTextBlack);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setMinHeight(dp(48));
        view.setTextColor(primary ? 0xffffffff : Theme.getColor(Theme.key_dialogTextBlue));
        view.setFocusable(true);
        view.setBackground(new RippleDrawable(
                ColorStateList.valueOf(primary ? 0x33ffffff : 0x207c17be),
                round(15, primary ? VIOLET : Theme.getColor(Theme.key_windowBackgroundGray)),
                round(15, 0xffffffff)));
        return view;
    }

    private static LinearLayout.LayoutParams row(int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(margin);
        return params;
    }

    private static GradientDrawable round(int radius, int color) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private static int dp(float value) {
        return AndroidUtilities.dp(value);
    }

    private static final class WaitingIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF orbit = new RectF();
        private ValueAnimator animator;
        private float rotation = 0.1f;

        private WaitingIcon(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()) {
                return;
            }
            animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(2700);
            animator.setInterpolator(new LinearInterpolator());
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.addUpdateListener(value -> {
                rotation = (float) value.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        @Override
        protected void onDetachedFromWindow() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            float radius = Math.min(x, y);
            float ring = radius * 0.86f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x247c17be);
            canvas.drawCircle(x, y, radius * 0.98f, paint);
            paint.setColor(0xff4a206a);
            canvas.drawCircle(x, y, radius * 0.61f, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.7f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(0x467c17be);
            canvas.drawCircle(x, y, ring, paint);
            orbit.set(x - ring, y - ring, x + ring, y + ring);
            paint.setColor(LAVENDER);
            canvas.drawArc(orbit, rotation * 360f, 73f, false, paint);

            paint.setStrokeWidth(dp(2.4f));
            canvas.drawCircle(x, y, radius * 0.31f, paint);
            canvas.drawLine(x, y, x, y - radius * 0.15f, paint);
            canvas.drawLine(x, y, x + radius * 0.13f, y + radius * 0.08f, paint);
        }
    }

}
