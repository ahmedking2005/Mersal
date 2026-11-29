package com.ahmed.mersal.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.ahmed.mersal.R

/**
 * Shaghal-style structural glass (VidLoader v1.14 language, Ahmed's design lock):
 * glow-orb background on every screen, frosted cards (translucent fill + 1dp bright
 * edge + 24dp radii), capsule buttons, floating glass bottom bar, large-title headers.
 * Simulated frosted surfaces — true blur-behind is not guaranteed across OEMs.
 */
object Glass {

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun glowBackground(context: Context): Int =
        if (isNight(context)) R.drawable.bg_glow else R.drawable.bg_glow_light

    fun cardDrawable(context: Context): Int =
        if (isNight(context)) R.drawable.glass_card else R.drawable.glass_card_light

    fun capsuleDrawable(context: Context): Int =
        if (isNight(context)) R.drawable.glass_capsule else R.drawable.glass_capsule_light

    fun barDrawable(context: Context): Int =
        if (isNight(context)) R.drawable.glass_bar else R.drawable.glass_bar_light

    fun textPrimary(context: Context): Int = if (isNight(context)) Color.parseColor("#F5F7FC") else Color.parseColor("#11141C")
    fun textSecondary(context: Context): Int = if (isNight(context)) Color.parseColor("#AEB8CC") else Color.parseColor("#4A5265")
    fun accent(): Int = Color.parseColor("#0A84FF")
    fun accentIndigo(): Int = Color.parseColor("#5E5CE6")

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun rootLayout(activity: Activity): LinearLayout {
        val root = LinearLayout(activity)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundResource(glowBackground(activity))
        root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        return root
    }

    fun largeTitle(context: Context, text: String, subtitle: String? = null): LinearLayout {
        val box = LinearLayout(context)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(context, 20), dp(context, 26), dp(context, 20), dp(context, 6))
        val title = TextView(context)
        title.text = text
        title.textSize = 30f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(textPrimary(context))
        box.addView(title)
        if (subtitle != null) {
            val sub = TextView(context)
            sub.text = subtitle
            sub.textSize = 14f
            sub.setTextColor(textSecondary(context))
            sub.setPadding(0, dp(context, 4), 0, 0)
            box.addView(sub)
        }
        return box
    }

    fun card(context: Context): LinearLayout {
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(cardDrawable(context))
        card.setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 8))
        card.layoutParams = lp
        return card
    }

    fun label(context: Context, text: String, size: Float = 15f, bold: Boolean = false, secondary: Boolean = false): TextView {
        val tv = TextView(context)
        tv.text = text
        tv.textSize = size
        if (bold) tv.typeface = Typeface.DEFAULT_BOLD
        tv.setTextColor(if (secondary) textSecondary(context) else textPrimary(context))
        return tv
    }

    fun primaryButton(context: Context, text: String, onClick: () -> Unit): Button {
        val b = Button(context)
        b.text = text
        b.textSize = 16f
        b.setTextColor(Color.WHITE)
        b.typeface = Typeface.DEFAULT_BOLD
        b.setBackgroundResource(R.drawable.glass_button_primary)
        b.setAllCaps(false)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 50)
        )
        lp.setMargins(0, dp(context, 8), 0, dp(context, 4))
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    fun capsuleButton(context: Context, text: String, onClick: () -> Unit): Button {
        val b = Button(context)
        b.text = text
        b.textSize = 14f
        b.setTextColor(textPrimary(context))
        b.setBackgroundResource(capsuleDrawable(context))
        b.setAllCaps(false)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(context, 42)
        )
        lp.setMargins(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4))
        b.layoutParams = lp
        b.setPadding(dp(context, 16), 0, dp(context, 16), 0)
        b.setOnClickListener { onClick() }
        return b
    }

    fun row(context: Context): LinearLayout {
        val r = LinearLayout(context)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return r
    }

    fun spacer(context: Context, heightDp: Int): View {
        val v = View(context)
        v.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(context, heightDp)
        )
        return v
    }
}
