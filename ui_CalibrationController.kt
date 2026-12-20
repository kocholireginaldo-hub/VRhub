package com.vrhub.proto

import android.widget.SeekBar
import android.widget.TextView

/**
 * Helper de binding de SeekBars aos parâmetros de calibração.
 */
object CalibrationController {

    fun bindSeekBar(
        seek: SeekBar,
        label: TextView,
        min: Float,
        max: Float,
        initial: Float,
        labelFormatter: (Float) -> String,
        onChange: (Float) -> Unit
    ) {
        val range = max - min
        seek.max = 1000
        seek.progress = ((initial - min) / range * 1000f).toInt().coerceIn(0, 1000)
        label.text = labelFormatter(initial)

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = min + (progress / 1000f) * range
                label.text = labelFormatter(value)
                if (fromUser) onChange(value)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    fun setSeekProgress(seek: SeekBar, min: Float, max: Float, value: Float) {
        val range = max - min
        seek.progress = ((value - min) / range * 1000f).toInt().coerceIn(0, 1000)
    }
}
