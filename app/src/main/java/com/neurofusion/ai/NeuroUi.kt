package com.neurofusion.ai

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowInsets
import android.widget.*

/** Presentation-only primitives; no model, backend or policy dependencies. */
internal class NeuroUi(private val activity: Activity) {
    var onImeVisibility: ((Boolean) -> Unit)? = null
    fun dp(value: Int) = (value * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun color(id: Int) = activity.getColor(id)
    private fun shape(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    fun screen() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(color(R.color.nf_background))
        setPadding(dp(16),dp(12),dp(16),dp(10))
        setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                onImeVisibility?.invoke(insets.isVisible(WindowInsets.Type.ime()))
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(dp(16)+safe.left, dp(12)+safe.top, dp(16)+safe.right, dp(10)+safe.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(dp(16)+insets.systemWindowInsetLeft,dp(12)+insets.systemWindowInsetTop,dp(16)+insets.systemWindowInsetRight,dp(10)+insets.systemWindowInsetBottom)
            }
            insets
        }
        requestApplyInsets()
    }
    fun row() = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun card() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(color(R.color.nf_surface),18,color(R.color.nf_border))
        setPadding(dp(12),dp(10),dp(12),dp(10))
    }
    fun title(value:String) = TextView(activity).apply {
        text=value; textSize=26f; typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL); setTextColor(color(R.color.nf_text))
    }
    fun caption(value:String) = TextView(activity).apply {
        text=value; textSize=12f; typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL); setTextColor(color(R.color.nf_muted)); letterSpacing=.025f
    }
    fun body(value:String) = TextView(activity).apply {
        text=value;textSize=14f;setTextColor(color(R.color.nf_text));setPadding(0,dp(5),0,dp(5))
    }
    fun space(parent:LinearLayout,height:Int) { parent.addView(android.view.View(activity),LinearLayout.LayoutParams(-1,dp(height))) }
    fun composer() = EditText(activity).apply {
        textSize=16f; setTextColor(color(R.color.nf_text));setHintTextColor(color(R.color.nf_muted))
        minHeight=dp(52); setPadding(dp(14),dp(12),dp(14),dp(12))
        background=shape(color(R.color.nf_surface),18,color(R.color.nf_border))
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }
    private fun action(value:String, filled:Boolean) = Button(activity).apply {
        text=value; isAllCaps=false; textSize=13f; minHeight=dp(48); minimumHeight=dp(48); minWidth=0; minimumWidth=0
        setPadding(dp(8),dp(8),dp(8),dp(8)); typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(color(R.color.nf_muted),color(if(filled) R.color.nf_on_accent else R.color.nf_text))))
        val normal=shape(color(if(filled) R.color.nf_accent else R.color.nf_surface),14,if(filled)null else color(R.color.nf_border))
        val states=android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled),shape(color(R.color.nf_background),14,color(R.color.nf_border)))
            addState(intArrayOf(),normal)
        }
        background=RippleDrawable(ColorStateList.valueOf(0x337F8DFF),states,null)
        stateListAnimator=null
    }
    fun primary(value:String)=action(value,true)
    fun secondary(value:String)=action(value,false)
}
