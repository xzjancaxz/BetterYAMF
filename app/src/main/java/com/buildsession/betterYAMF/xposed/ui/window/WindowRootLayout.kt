package com.buildsession.betterYAMF.xposed.ui.window

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.constraintlayout.widget.ConstraintLayout

/**
 * Root container of the floating window. It only observes touch events (after
 * every child has had its chance) so the window can be raised above other
 * YAMF overlay windows when it is tapped.
 */
class WindowRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ConstraintLayout(context, attrs, defStyleAttr) {

    var onTouchEventListener: ((MotionEvent) -> Unit)? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouchEventListener?.invoke(ev)
        return super.dispatchTouchEvent(ev)
    }
}
