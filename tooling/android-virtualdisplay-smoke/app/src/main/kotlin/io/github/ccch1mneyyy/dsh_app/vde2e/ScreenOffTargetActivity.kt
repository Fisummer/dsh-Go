package io.github.ccch1mneyyy.dsh_app.vde2e

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ScreenOffTargetActivity : Activity() {
    private lateinit var actionButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionButton = Button(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            gravity = Gravity.CENTER
            textSize = 22f
            setBackgroundColor(Color.rgb(24, 90, 188))
            setTextColor(Color.WHITE)
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = formatLabel(clickCount.get(), lastKeyCode.get())
            text = formatLabel(clickCount.get(), lastKeyCode.get())
            setOnClickListener {
                val next = clickCount.incrementAndGet()
                updateLabel(next, lastKeyCode.get())
            }
        }
        setContentView(actionButton)
        actionButton.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        resumed.set(true)
        actionButton.requestFocus()
    }

    override fun onPause() {
        resumed.set(false)
        super.onPause()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP &&
            (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_BACK)
        ) {
            lastKeyCode.set(event.keyCode)
            updateLabel(clickCount.get(), event.keyCode)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun updateLabel(clicks: Int, key: Int) {
        val label = formatLabel(clicks, key)
        actionButton.text = label
        actionButton.contentDescription = label
        actionButton.invalidate()
    }

    companion object {
        val resumed = AtomicBoolean(false)
        val clickCount = AtomicInteger(0)
        val lastKeyCode = AtomicInteger(0)

        fun resetState() {
            resumed.set(false)
            clickCount.set(0)
            lastKeyCode.set(0)
        }

        fun formatLabel(clicks: Int, key: Int): String = "Count:$clicks Key:$key"
    }
}
