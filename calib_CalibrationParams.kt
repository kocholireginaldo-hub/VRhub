package com.vrhub.proto

/**
 * Parâmetros simétricos de calibração do visor VR.
 * Valores em pixels de tela, exceto onde indicado.
 */
data class CalibrationParams(
    var scale: Float = 1.0f,
    var separationPx: Float = 0f,
    var verticalOffsetPx: Float = 0f,
    var windowWidthPx: Float = 780f,
    var windowHeightPx: Float = 780f,
    var overlapPx: Float = 0f,
    var scaleLeft: Float = 1.0f,
    var scaleRight: Float = 1.0f,
    var maskShape: Int = 0,          // 0 = círculo, 1 = rounded rect
    var cornerRadiusPx: Float = 40f,
    var drawLeftFirst: Boolean = true,
    var centerDivider: Boolean = true
) {
    companion object {
        const val DEFAULT_WINDOW_DIAMETER_PX = 780f
        const val WINDOW_DIAMETER_MM = 59.7f
        const val FALLBACK_PX_PER_MM = 20.0f

        const val IPD_NEAR_MM = 52.5f
        const val IPD_CENTER_MM = 58.5f
        const val IPD_FAR_MM = 64.5f

        fun createDefault(): CalibrationParams = CalibrationParams()

        /**
         * Preset com separação baseada em IPD alvo (mm → px via densidade real).
         */
        fun createPreset(ipdMm: Float, pxPerMm: Float): CalibrationParams {
            val separation = ipdMm * pxPerMm
            val windowPx = WINDOW_DIAMETER_MM * pxPerMm
            return CalibrationParams(
                scale = 1.0f,
                separationPx = separation,
                verticalOffsetPx = 0f,
                windowWidthPx = windowPx,
                windowHeightPx = windowPx,
                overlapPx = 0f,
                scaleLeft = 1.0f,
                scaleRight = 1.0f,
                maskShape = 1,
                cornerRadiusPx = 40f,
                drawLeftFirst = true,
                centerDivider = true
            )
        }
    }

    fun copyOf(): CalibrationParams = CalibrationParams(
        scale, separationPx, verticalOffsetPx,
        windowWidthPx, windowHeightPx, overlapPx,
        scaleLeft, scaleRight, maskShape, cornerRadiusPx, drawLeftFirst, centerDivider
    )
}
