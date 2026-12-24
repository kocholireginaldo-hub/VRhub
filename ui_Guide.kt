package com.vrhub.proto

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Guia de uso e aviso de jogos, desenhados por cima da tela (Cinema e Modo Jogo). */
object Guide {

    private const val PREFS = "vrhub_ui"
    private const val TAG_VIEW = "vrhub_guide"

    private const val GAME_NOTICE =
        "Os jogos são controlados pelo controle (Bluetooth ou USB). O visor não substitui o controle: " +
            "não há movimento das mãos, e girar a cabeça não move a câmera do jogo.\n\n" +
            "Antes de colocar no visor, abra o jogo e confirme que o controle funciona nele. " +
            "Nem todo jogo aceita controle.\n\n" +
            "Para tocar na tela, use \"Ocultar VR\" no menu."

    private class Page(val title: String, val body: String, val choices: List<List<Pair<String, () -> Unit>>>)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun seen(c: Context) = prefs(c).getBoolean("guide_done", false)

    fun hideGameNotice(c: Context) = prefs(c).getBoolean("hide_game_notice", false)

    fun show(
        root: FrameLayout, context: Context, scene: CinemaScene,
        quick: QuickAdjust, panel: ControlPanel
    ) {
        fun choose(action: () -> Unit): () -> Unit = {
            action()
            panel.sync()
        }
        val pages = listOf(
            Page(
                "Bem-vindo ao VR Hub",
                "Sua experiência em realidade virtual: vídeos, streaming e jogos em uma tela gigante à sua frente.",
                emptyList()
            ),
            Page(
                "Lentes",
                "Escolha a distância entre as imagens que ficar mais confortável no seu visor.",
                listOf(listOf(
                    "Perto" to choose { panel.applyPreset(0) },
                    "Centro" to choose { panel.applyPreset(1) },
                    "Longe" to choose { panel.applyPreset(2) }
                ))
            ),
            Page(
                "Seu jeito de assistir",
                "Escolha o modo da tela e a sua posição.",
                listOf(
                    listOf(1, 2, 0).map { mode ->
                        ScreenFormats.NAMES[mode] to choose { quick.selectFormat(mode) }
                    },
                    listOf(
                        "Sentado" to choose { quick.setSeated(true) },
                        "Deitado" to choose { quick.setSeated(false) }
                    )
                )
            ),
            Page("Atenção, jogadores", GAME_NOTICE, emptyList()),
            Page(
                "No visor",
                "Olhe para baixo para abrir o menu e mantenha o olhar no botão para selecionar.\n\n" +
                    "Se a tela parecer acompanhar a sua cabeça, diminua o campo de visão (FOV) no painel.\n\n" +
                    "Este guia fica disponível no botão \"Guia de uso\".",
                emptyList()
            )
        )

        var index = 0
        val overlay = container(root, context)
        fun render() {
            val page = pages[index]
            val col = column(context, page.title, page.body)
            for (line in page.choices) {
                val buttons = line.map { (label, action) ->
                    button(context, label) { }.also { b ->
                        b.setOnClickListener {
                            action()
                            // Marca a opção escolhida dentro da linha
                            val parent = b.parent as ViewGroup
                            for (i in 0 until parent.childCount) parent.getChildAt(i).alpha = 0.45f
                            b.alpha = 1f
                        }
                    }
                }
                col.addView(row(context, buttons))
            }
            val last = index == pages.size - 1
            val finish = {
                prefs(context).edit().putBoolean("guide_done", true).apply()
                root.removeView(overlay)
                scene.requestRecenterCountdown()
            }
            val nav = ArrayList<Button>()
            if (index > 0) nav.add(button(context, "Voltar") { index--; render() })
            if (!last) nav.add(button(context, "Pular") { finish() })
            nav.add(button(context, if (last) "Concluir" else "Próximo") {
                if (last) finish() else { index++; render() }
            })
            col.addView(row(context, nav))
            fill(overlay, context, col)
        }
        render()
    }

    /** Aviso antes de abrir um jogo, com a opção de não mostrar de novo. */
    fun showGameNotice(root: FrameLayout, context: Context, onContinue: () -> Unit) {
        val overlay = container(root, context)
        val col = column(context, "Atenção, jogadores", GAME_NOTICE)
        val never = CheckBox(context).apply {
            text = "Não mostrar novamente"
            setTextColor(Color.WHITE)
        }
        col.addView(never)
        col.addView(row(context, listOf(
            button(context, "Cancelar") { root.removeView(overlay) },
            button(context, "Continuar") {
                if (never.isChecked) prefs(context).edit().putBoolean("hide_game_notice", true).apply()
                root.removeView(overlay)
                onContinue()
            }
        )))
        fill(overlay, context, col)
    }

    private fun container(root: FrameLayout, context: Context): FrameLayout {
        root.findViewWithTag<View>(TAG_VIEW)?.let { root.removeView(it) }
        val overlay = FrameLayout(context).apply {
            tag = TAG_VIEW
            setBackgroundColor(Color.parseColor("#F2101014"))
            isClickable = true // não deixa o toque passar para o que está atrás
        }
        root.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        return overlay
    }

    private fun dp(c: Context, value: Int) = (value * c.resources.displayMetrics.density).toInt()

    private fun fill(overlay: FrameLayout, context: Context, col: LinearLayout) {
        overlay.removeAllViews()
        overlay.addView(
            ScrollView(context).apply { addView(col) },
            FrameLayout.LayoutParams(dp(context, 520), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
    }

    private fun column(context: Context, title: String, body: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
        addView(TextView(context).apply {
            text = title
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#03DAC6"))
        })
        addView(TextView(context).apply {
            text = body
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, dp(context, 8), 0, dp(context, 8))
        })
    }

    private fun button(context: Context, label: String, click: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        setOnClickListener { click() }
    }

    private fun row(context: Context, buttons: List<Button>) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        for (b in buttons) addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
}
