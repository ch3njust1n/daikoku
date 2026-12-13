package com.budgetpilot.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.widget.RemoteViews
import com.budgetpilot.app.MainActivity
import com.budgetpilot.app.R
import com.budgetpilot.app.data.BudgetPilotDbHelper
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

class DailySpendWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        for (id in appWidgetIds) {
            updateSingle(context, appWidgetManager, id)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle?,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        updateSingle(context, appWidgetManager, appWidgetId)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        updateAll(context)
    }

    companion object {
        fun updateAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DailySpendWidgetProvider::class.java))
            if (ids.isEmpty()) return
            for (id in ids) {
                updateSingle(context, mgr, id)
            }
        }

        private fun updateSingle(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val db = BudgetPilotDbHelper.getInstance(context)
            val snap = db.buildSnapshot()
            val an = snap.analytics

            val dailyBudget = max(1.0, an.dailySafeToSpend + an.todaySpend)
            val remainingToday = max(0.0, an.dailySafeToSpend)
            val spentToday = max(0.0, an.todaySpend)
            val usedFraction = (spentToday / dailyBudget).toFloat().coerceIn(0f, 1f)
            val isAtLimit = remainingToday <= 0.5 && spentToday > 0.0

            val ringBitmap = renderCircularDialBitmap(
                remainingToday = remainingToday,
                usedFraction = usedFraction,
                isAtLimit = isAtLimit,
            )

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(
                context,
                widgetId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val views = RemoteViews(context.packageName, R.layout.widget_daily_spend).apply {
                setImageViewBitmap(R.id.widget_ring_image, ringBitmap)
                setOnClickPendingIntent(R.id.widget_root, pi)
            }
            mgr.updateAppWidget(widgetId, views)
        }

        /**
         * Renders a sleek, modern floating circular widget:
         * - Dark smoked-glass circular dial (no white square)
         * - Smooth sweep gradient ring that progresses toward warm coral-red as daily usage approaches 100%
         * - Minimal center display showing ONLY today's remaining limit
         */
        private fun renderCircularDialBitmap(
            remainingToday: Double,
            usedFraction: Float,
            isAtLimit: Boolean,
        ): Bitmap {
            // 320x320 ARGB_8888 = ~409 KB (comfortably under Android's 1 MB Binder IPC RemoteViews limit)
            val bmpSize = 320
            val size = 480f
            val bmp = Bitmap.createBitmap(bmpSize, bmpSize, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val scaleFactor = bmpSize / size
            canvas.scale(scaleFactor, scaleFactor)
            val cx = size / 2f
            val cy = size / 2f
            val outerRadius = size / 2f - 10f

            // 1. Sleek circular smoked-glass background with subtle radial depth
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = RadialGradient(
                    cx,
                    cy * 0.72f,
                    outerRadius * 1.15f,
                    intArrayOf(
                        Color.parseColor("#F01C2230"),
                        Color.parseColor("#F20F131C"),
                    ),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, outerRadius, bgPaint)

            // Hairline translucent outer border for glass definition
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = Color.parseColor("#2AFFFFFF")
            }
            canvas.drawCircle(cx, cy, outerRadius - 1.5f, borderPaint)

            // 2. Recessed circular track
            val stroke = 26f
            val ringRadius = outerRadius - 28f
            val oval = RectF(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)

            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                color = Color.parseColor("#1DFFFFFF")
            }
            canvas.drawArc(oval, 0f, 360f, false, trackPaint)

            // 3. Smooth SweepGradient arc: Emerald -> Indigo/Teal -> Warm Amber -> Soft Coral-Rose as it nears 100%
            val sweepAngle = if (isAtLimit) {
                360f
            } else {
                (360f * usedFraction).coerceIn(0f, 360f)
            }

            if (sweepAngle > 0.5f) {
                val gradientColors = intArrayOf(
                    Color.parseColor("#34D399"), // 0%: Mint / Emerald (fresh)
                    Color.parseColor("#38BDF8"), // 30%: Soft Sky
                    Color.parseColor("#818CF8"), // 55%: Modern Indigo
                    Color.parseColor("#FBBF24"), // 78%: Warm Amber
                    Color.parseColor("#F43F5E"), // 95%: Soft Coral-Rose
                    Color.parseColor("#E11D48"), // 100%: Refined Crimson-Rose
                )
                val gradientStops = floatArrayOf(0f, 0.28f, 0.54f, 0.76f, 0.92f, 1.0f)
                val sweepShader = SweepGradient(cx, cy, gradientColors, gradientStops).apply {
                    val m = Matrix()
                    m.setRotate(-90f, cx, cy)
                    setLocalMatrix(m)
                }

                // Soft ambient glow behind the active arc
                val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke + 12f
                    strokeCap = Paint.Cap.ROUND
                    shader = sweepShader
                    alpha = 48
                }
                canvas.drawArc(oval, -90f, sweepAngle, false, glowPaint)

                // Crisp main gradient ring
                val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = stroke
                    strokeCap = Paint.Cap.ROUND
                    shader = sweepShader
                }
                canvas.drawArc(oval, -90f, sweepAngle, false, ringPaint)

                // Subtle luminous dot at the tip of the arc when partially filled
                if (sweepAngle in 10f..352f) {
                    val rad = Math.toRadians((-90.0 + sweepAngle))
                    val tipX = cx + (ringRadius * cos(rad)).toFloat()
                    val tipY = cy + (ringRadius * sin(rad)).toFloat()
                    val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = Color.parseColor("#E6FFFFFF")
                    }
                    canvas.drawCircle(tipX, tipY, 5.5f, tipPaint)
                }
            } else {
                // 0% spent today: subtle emerald start dot at 12 o'clock so ring feels alive
                val startDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.parseColor("#34D399")
                }
                canvas.drawCircle(cx, cy - ringRadius, stroke * 0.42f, startDotPaint)
            }

            // 4. Minimalist center typography: ONLY remaining limit for today
            val amountStr = "$${remainingToday.roundToInt()}"
            val numSize = when {
                amountStr.length >= 5 -> 78f
                amountStr.length == 4 -> 92f
                else -> 108f
            }
            val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isAtLimit) Color.parseColor("#FDA4AF") else Color.parseColor("#F8FAFC")
                textSize = numSize
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                letterSpacing = -0.03f
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isAtLimit) Color.parseColor("#FB7185") else Color.parseColor("#94A3B8")
                textSize = 26f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
                letterSpacing = 0.14f
            }

            canvas.drawText(amountStr, cx, cy + 20f, numPaint)
            canvas.drawText(if (isAtLimit) "LIMIT HIT" else "LEFT TODAY", cx, cy + 64f, labelPaint)

            return bmp
        }
    }
}
