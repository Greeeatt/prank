package com.greeeatt.tvviewer;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import java.util.Locale;

public final class ViewerActivity extends Activity {
    private static final String PREFS = "tv_viewer_progress";
    private static final String KEY_STARTED_AT = "started_at";
    private static final long TOTAL_DURATION_MS = 3L * 60L * 60L * 1000L;
    private static final long PAUSE_EVERY_MS = 15L * 60L * 1000L;
    private static final long PAUSE_LENGTH_MS = 60L * 1000L;

    private SharedPreferences preferences;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Configure only window flags here. Do not request WindowInsetsController
        // until after content has been attached to the window.
        prepareWindowBasics();

        preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        long startedAt = getIntent().getBooleanExtra("reset_progress", false)
                ? System.currentTimeMillis()
                : preferences.getLong(KEY_STARTED_AT, 0L);
        if (startedAt <= 0L) startedAt = System.currentTimeMillis();
        preferences.edit().putLong(KEY_STARTED_AT, startedAt).apply();

        setContentView(new UpdateScreen(this, startedAt));

        // DecorView is attached during the first traversal. Apply immersive mode
        // asynchronously after attachment; some TV firmware returns null or
        // throws from Window.getInsetsController() before that point.
        getWindow().getDecorView().post(this::applyImmersiveMode);
    }

    private void prepareWindowBasics() {
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.rgb(13, 17, 23));
        getWindow().setNavigationBarColor(Color.rgb(13, 17, 23));
    }

    private void applyImmersiveMode() {
        final View decor = getWindow().getDecorView();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                // View.getWindowInsetsController() explicitly returns null when
                // the view is not yet attached. The legacy flags below are a
                // safe fallback for custom or incomplete TV window implementations.
                WindowInsetsController controller = decor.getWindowInsetsController();
                if (controller != null) {
                    controller.hide(
                            WindowInsets.Type.statusBars() |
                            WindowInsets.Type.navigationBars()
                    );
                    controller.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    );
                    return;
                }
            } catch (RuntimeException ignored) {
                // Continue with the compatibility path. Never crash the Activity
                // just because a TV firmware has a partial WindowInsets implementation.
            }
        }

        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().post(this::applyImmersiveMode);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        getWindow().getDecorView().post(this::applyImmersiveMode);
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    private static final class UpdateScreen extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final RectF rect = new RectF();
        private final long startedAt;
        private final String[] phases = {
                "Проверка системных компонентов",
                "Подготовка системных файлов",
                "Установка системных компонентов",
                "Обновление системных библиотек",
                "Оптимизация системных служб",
                "Проверка целостности компонентов",
                "Обновление интерфейсных модулей",
                "Настройка системных ресурсов"
        };

        UpdateScreen(Context context, long startedAt) {
            super(context);
            this.startedAt = startedAt;
            setFocusable(true);
            setFocusableInTouchMode(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            final int width = getWidth();
            final int height = getHeight();
            if (width <= 0 || height <= 0) return;

            canvas.drawColor(Color.rgb(13, 17, 23));
            float scale = Math.min(width / 1920f, height / 1080f);
            scale = Math.max(0.55f, Math.min(2.4f, scale));
            float cx = width / 2f;

            long elapsed = Math.max(0L, System.currentTimeMillis() - startedAt);
            long completePauses = elapsed / PAUSE_EVERY_MS;
            long currentCycle = elapsed % PAUSE_EVERY_MS;
            long paused = completePauses * PAUSE_LENGTH_MS
                    + Math.min(currentCycle, PAUSE_LENGTH_MS);
            long activeElapsed = Math.max(0L, elapsed - paused);
            long activeTarget = TOTAL_DURATION_MS
                    - (TOTAL_DURATION_MS / PAUSE_EVERY_MS) * PAUSE_LENGTH_MS;
            double x = Math.min(1.0, activeElapsed / (double) activeTarget);
            double eased = 0.78 * x + 0.22 * Math.pow(x, 2.15);
            double progress = x >= 1.0 ? 99.0 : Math.min(99.0, 1.0 + 98.0 * eased);
            int percent = (int) Math.floor(progress);
            int step = Math.min(48, Math.max(1,
                    (int) Math.floor((progress - 1.0) / 98.0 * 47.0) + 1));
            boolean isPaused = currentCycle < PAUSE_LENGTH_MS && elapsed > 0L && x < 1.0;

            drawSpinner(canvas, cx, height * 0.205f, 53f * scale, scale);
            drawCentered(canvas,
                    "Установка критического обновления",
                    cx, height * 0.355f, 43f * scale,
                    Color.rgb(243, 246, 250), true, width * 0.90f);
            drawCentered(canvas,
                    "системы Android TV",
                    cx, height * 0.355f + 52f * scale, 43f * scale,
                    Color.rgb(243, 246, 250), true, width * 0.90f);

            String phase = progress >= 99.0
                    ? "Завершение установки системных компонентов"
                    : phases[Math.min(phases.length - 1, (step - 1) / 6)];
            drawCentered(canvas, phase, cx, height * 0.485f,
                    25f * scale, Color.rgb(155, 168, 183), false, width * 0.88f);

            float barWidth = Math.min(width * 0.70f, 1080f * scale);
            float barLeft = cx - barWidth / 2f;
            float metaY = height * 0.625f;
            drawText(canvas, "Шаг " + step + " из 48 — " + percent + "%",
                    barLeft, metaY, 24f * scale,
                    Color.rgb(215, 225, 236), false, Paint.Align.LEFT);
            drawText(canvas, percent + "%", barLeft + barWidth, metaY,
                    34f * scale, Color.rgb(243, 246, 250), true, Paint.Align.RIGHT);

            float barTop = height * 0.665f;
            float barHeight = Math.max(8f * scale, 12f * scale);
            rect.set(barLeft, barTop, barLeft + barWidth, barTop + barHeight);
            paint.setColor(Color.rgb(38, 52, 69));
            paint.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(rect, barHeight / 2f, barHeight / 2f, paint);

            rect.set(barLeft, barTop, barLeft + barWidth * (float) progress / 100f,
                    barTop + barHeight);
            paint.setColor(Color.rgb(112, 167, 255));
            canvas.drawRoundRect(rect, barHeight / 2f, barHeight / 2f, paint);

            String elapsedText = isPaused
                    ? "Выполняется проверка компонентов"
                    : "Выполняется установка";
            long remainingMs = Math.max(0L, TOTAL_DURATION_MS - elapsed);
            String remainingText = progress >= 99.0
                    ? "Осталось времени: менее 1 минуты"
                    : "Оставшееся время: " + formatDuration(remainingMs);
            drawText(canvas, elapsedText, barLeft, height * 0.715f,
                    20f * scale, Color.rgb(155, 168, 183), false, Paint.Align.LEFT);
            drawText(canvas, remainingText, barLeft + barWidth, height * 0.715f,
                    20f * scale, Color.rgb(155, 168, 183), false, Paint.Align.RIGHT);

            drawWarning(canvas, cx, height * 0.835f, width, scale);
            postInvalidateDelayed(32L);
        }

        private void drawSpinner(Canvas canvas, float cx, float cy, float radius, float scale) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(8f * scale);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Color.rgb(38, 52, 69));
            canvas.drawCircle(cx, cy, radius, paint);
            rect.set(cx - radius, cy - radius, cx + radius, cy + radius);
            paint.setColor(Color.rgb(112, 167, 255));
            float rotation = (SystemClock.uptimeMillis() % 1450L) * 360f / 1450f;
            canvas.drawArc(rect, rotation - 95f, 278f, false, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawWarning(Canvas canvas, float cx, float cy, int width, float scale) {
            float boxWidth = Math.min(width * 0.74f, 1040f * scale);
            float boxHeight = 76f * scale;
            rect.set(cx - boxWidth / 2f, cy - boxHeight / 2f,
                    cx + boxWidth / 2f, cy + boxHeight / 2f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.rgb(34, 31, 27));
            canvas.drawRoundRect(rect, 13f * scale, 13f * scale, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.4f * scale);
            paint.setColor(Color.rgb(91, 70, 47));
            canvas.drawRoundRect(rect, 13f * scale, 13f * scale, paint);
            paint.setStyle(Paint.Style.FILL);
            drawCentered(canvas,
                    "ВНИМАНИЕ: Не выключайте телевизор и не отключайте его от сети.",
                    cx, cy + 7f * scale, 21f * scale,
                    Color.rgb(232, 181, 107), false, boxWidth - 36f * scale);
        }

        private void drawCentered(Canvas canvas, String text, float cx, float baseline,
                                  float size, int color, boolean medium, float maxWidth) {
            paint.setTypeface(medium
                    ? android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    : android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
            paint.setTextSize(size);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.CENTER);
            if (paint.measureText(text) <= maxWidth) {
                canvas.drawText(text, cx, baseline, paint);
                return;
            }
            String[] words = text.split(" ");
            StringBuilder line = new StringBuilder();
            float lineHeight = size * 1.2f;
            java.util.ArrayList<String> wrapped = new java.util.ArrayList<>();
            for (String word : words) {
                String candidate = line.length() == 0 ? word : line + " " + word;
                if (paint.measureText(candidate) > maxWidth && line.length() > 0) {
                    wrapped.add(line.toString());
                    line.setLength(0);
                    line.append(word);
                } else {
                    if (line.length() > 0) line.append(' ');
                    line.append(word);
                }
            }
            if (line.length() > 0) wrapped.add(line.toString());
            float firstBaseline = baseline - (wrapped.size() - 1) * lineHeight / 2f;
            for (int i = 0; i < wrapped.size(); i++) {
                canvas.drawText(wrapped.get(i), cx, firstBaseline + i * lineHeight, paint);
            }
        }

        private void drawText(Canvas canvas, String text, float x, float y,
                              float size, int color, boolean medium, Paint.Align align) {
            paint.setTypeface(medium
                    ? android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    : android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL));
            paint.setTextSize(size);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(align);
            canvas.drawText(text, x, y, paint);
        }

        private String formatDuration(long milliseconds) {
            long minutes = Math.max(0L, (milliseconds + 59_999L) / 60_000L);
            long hours = minutes / 60L;
            long rest = minutes % 60L;
            return hours > 0L
                    ? String.format(Locale.getDefault(), "%d ч %d мин", hours, rest)
                    : String.format(Locale.getDefault(), "%d мин", minutes);
        }
    }
}
