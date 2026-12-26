# PROJECT_STATE - VR Hub (Android, VR Box G10 + Galaxy S24 Ultra)

Ultima atualizacao: v2.1.1 (3D: suavidade das bordas e reducao em movimento). Responsavel tecnico: Claude. Executor: Grok. Ponte: proprietaria do projeto.

## Arquitetura (decisoes)
- Kotlin + OpenGL ES 3.0, shaders proprios. Sem Cardboard SDK / Unity (mais flexibilidade para calibracao).
- Repositorio PLANO (todos os arquivos na raiz, sem subpastas). O workflow .github/workflows/build.yml copia *.kt, AndroidManifest.xml e app.build.gradle.kts para a estrutura Gradle e roda `gradle assembleDebug` (Gradle 8.7, JDK 17, AGP 8.5.x). APK fica em Actions > Build APK > Artifacts.
- Janelas dos olhos desenhadas por shader SDF (circulo / retangulo arredondado). Padrao de fabrica = calibracao da proprietaria (janela ~60 mm, retangulo arredondado, separacao 58,5 mm = preset Centro).
- Presets de separacao: Perto 52,5 / Centro 58,5 / Longe 64,5 mm (convertidos em px pela densidade real da tela).
- Cinema: tela virtual por ray casting no fragment shader (sem FBO), plano ou cilindro (curvatura), tamanho em graus, rastreamento 3DoF (GAME_ROTATION_VECTOR), correcao de lente k1/k2 (padrao 0), video via MediaPlayer + SurfaceTexture.
- Menu pelo olhar: olhar para baixo mostra "Menu"; segurar a bolinha ~1,6 s ativa. Itens: Inicio, barra de progresso, -10s, tocar/pausar, +10s, loop, volume, X.
- Launcher (v1.4): abre ao iniciar o app; grade de videos do aparelho (MediaStore + miniaturas), paginas, "Escolher arquivo" e "Calibracao"; selecao pelo olhar (segurar ~1,4 s). Permissao de leitura de videos pedida na primeira abertura.

## Decisoes v1.5.0 (ideias trazidas do Grok/Gemini, revisadas e consolidadas por Claude)
1. Divisao central rigida: cada olho e recortado (GL_SCISSOR_TEST) na sua metade fisica da tela, em TODOS os modos (calibracao, launcher, cinema). DECISAO v1.6: a divisao e SEMPRE ligada. O modo antigo (janelas sobrepostas) foi removido: sairam do painel "Divisao central rigida", "Sobreposicao" e "Esq. primeiro" (campos ficam no perfil JSON so por compatibilidade, ignorados). O head tracking continua olhando "para dentro" do espaco virtual: o recorte e so no framebuffer fisico.
2. Escala ancorada no centro de cada lente: JA era assim (janela centrada em +-separacao/2; escala e separacao sao ajustes independentes). Padrao do Cinema subiu para 130 graus. Curvatura vertical: NAO implementada (ajuste opcional futuro, se o entortamento ao olhar para cima/baixo incomodar).
3. Recentralizacao por contagem regressiva: item "Recentrar" (icone de olho) no menu de olhar para baixo, ativado segurando ~2 s. Pausa o video, mostra contagem de 5 s fixa na frente do olhar ("Olhe para frente na posicao desejada"), no zero salva a nova referencia, fecha o menu e retoma o play se estava tocando. Logica separada em ui_RecenterCountdown.kt (sem OpenGL) e menu com modo compacto (VrMenu.compact: Recentrar + Parar) para o modo Jogo.
- Referencia da cabeca: ao recentralizar guarda frente/direita/cima completos (nao so a direcao horizontal). Funciona deitado/reclinado. Com inclinacao lateral pequena (<12 graus) a vertical "encaixa" na gravidade.
- O menu pelo olhar agora usa a referencia da cabeca (olhar para baixo = abaixo da referencia).

## Captura de jogos (v1.6 - EXPERIMENTAL, nao validada em aparelho)
- Fluxo (feito com o celular FORA do visor): 1) abrir o jogo; 2) voltar ao VR Hub; 3) painel > "Captura VR (jogo)"; 4) permitir "Exibir sobre outros apps" e notificacoes (so na primeira vez); 5) no dialogo do Android escolher "Um unico app" e o jogo; 6) abrir o jogo pelos recentes e colocar o celular no visor.
- A sobreposicao (TYPE_APPLICATION_OVERLAY, nao focalizavel e nao tocavel) fica sobre o jogo; o jogo mantem foco e recebe o controle Bluetooth direto. Menu pelo olhar compacto: Recentrar (contagem de 5 s) e Parar.
- Limites conhecidos: jogo precisa estar aberto para aparecer no dialogo; apps com FLAG_SECURE/DRM nao sao capturados; no Android 14+ o consentimento e por sessao; latencia ainda nao medida.

## Estado lido do repositorio na v1.9.4 (versoes 1.7 a 1.9.4 feitas fora desta sessao)
- Arquivos presentes alem dos anteriores: ui_ControlPanel.kt (painel compartilhado em secoes retrateis, usado no app e na sobreposicao), cinema_QuickAdjust.kt (lentes, zoom em 4 niveis com Confirmar/Cancelar, 3 formatos de tela: Imersivo / Sala de TV / Cinema, Sentado/Deitado), cinema_AppLibrary.kt (lista de apps/jogos), ui_Guide.kt (guia de uso).
- Pendente de teste do proprietario: v1.9.x.

## Motor 3D (v2.0.0 - EXPERIMENTAL)
- Decisao do proprietario: o foco e 2D->3D para videos E jogos (conteudo 3D lado a lado fica para depois; e trivial de somar).
- Como funciona: a cada quadro novo, uma passagem pequena (256x144) gera um mapa de profundidade em textura R8 (perto=1, longe=0) com mistura temporal. No shader da tela virtual, cada olho amostra o quadro deslocado horizontalmente em (profundidade - convergencia) x intensidade, com 3 iteracoes para refinar (parallax). Deslocamento maximo por olho = 0,5 grau na intensidade 1,0 (escala pelo tamanho angular da tela, para manter o conforto).
- Fonte de profundidade ATUAL = heuristica simples (parte de baixo = perto, leve luminosidade/nitidez), so para validar o motor, os controles e o desempenho. NAO e IA.
- Controles: menu de olhar > Ajustes > 3D (Desligado/Suave/Medio/Forte = 0/0,6/1,0/1,5) e painel > "3D (profundidade)" (intensidade 0-200% e plano da tela/convergencia). Intensidade e salva por modo (Cinema e Jogo separados); convergencia e comum.
- Proximo: trocar a heuristica por IA (MiDaS small via LiteRT/TFLite GPU, depois Depth Anything V2 Small). Numeros do fabricante: Depth Anything V2 Small ~59 ms no NPU do S24 (modelo de 94 MB); MiDaS small quantizado ~1 ms em S23 Ultra (16,6 MB) e fp16 de ~33 MB roda na GPU. O modelo deve ser baixado pelo workflow na hora de compilar (limite de 25 MB por arquivo no site do GitHub).
- Limites esperados: falhas nas bordas de objetos, textos/HUD podem se deformar, jogos pesados aumentam aquecimento; conteudo nunca sera igual a 3D nativo.

## IA de profundidade (v2.1.0 - EXPERIMENTAL)
- Modelo: MiDaS v2.1 small (fp16, 256x256, ~33 MB, licenca MIT) do repositorio litert-community/MiDaS-small (Hugging Face). Baixado UMA vez pelo proprio app (precisa de internet na primeira vez) para a pasta interna do app; nao entra no repositorio nem no APK.
- Biblioteca: TensorFlow Lite 2.16.1 (+ GPU delegate), so arm64-v8a. Inferencia em thread propria (ai_DepthEstimator.kt), ~15 quadros por segundo; o shader do 3D continua a 60 FPS usando o ultimo mapa. Se a GPU/modelo/download falhar, avisa e volta sozinho para a profundidade simples.
- Fluxo no GL: quadro (textura externa) -> FBO 256x256 -> glReadPixels -> estimador -> mapa R8 -> glTexSubImage2D -> mesmo shader de deslocamento da v2.0.
- Controle: painel > 3D (profundidade) > "IA de profundidade" (ligada por padrao, salva junto das configuracoes do Cinema).
- Risco conhecido: nao compilado/testado em aparelho; classes TFLite GPU em 2.16.1; leitura de pixels pode causar pequenos engasgos. Plano B se o modelo nao rodar na GPU: modelo quantizado ou Depth Anything V2 Small (NPU, ~59 ms no S24 segundo o fabricante).

## 3D - ajuste fino (v2.1.1)
- Relato do proprietario: parado fica bom; em movimento aparecem "miragens" nas bordas de personagens (jogo e filmes). Causas: mapa de profundidade atrasado em relacao ao quadro, mapa pequeno (256x256) e preenchimento de areas escondidas.
- Medidas: (1) "Suavidade das bordas" = filtro bilateral cruzado horizontal no shader (profundidade presa as bordas de cor do quadro atual); (2) "Reduzir o 3D em movimento" = mede a mudanca entre quadros (CPU, sobre os 256x256 que vao para a IA) e diminui o deslocamento com ataque rapido e soltura lenta; (3) IA atualiza ate ~25 vezes por segundo (antes ~15).
- Se ainda incomodar: modelo melhor (Depth Anything V2 Small no NPU), preenchimento de buracos mais esperto, atualizacao do mapa compensada por movimento.

## REGRA DE ENTRADA (controles)
- Modo Cinema/Launcher: o app consome o controle Bluetooth (A play/pausa, L1/R1 -/+10s, Y recentraliza; volume = volume do sistema).
- Modo Jogo (futuro): o app NAO pode consumir nenhuma tecla. A sobreposicao VR sera nao focalizavel/nao tocavel e o controle vai direto ao jogo.

## Funcionalidades
- Validado no aparelho: estereo + calibracao (v1.0), correcao de centro/camera (v1.0.1), Cinema basico com rastreamento e video (v1.1), tela imensa + curvatura + controle Bluetooth (v1.2).
- Validado: menu pelo olhar (v1.3).
- Validado: Launcher (v1.4).
- Validado: v1.5 (divisao central, recentralizar com contagem, referencia completa).
- Aguardando teste: captura de jogos (v1.6), correcao de lente k1/k2, loop.
- Nao implementado: lista de apps/jogos no launcher, jogos/emuladores com remapeamento de controle, profundidade 2D->3D, assinatura fixa do APK, release estavel.

## Tarefas
- GRK-001 (prototipo estereo): integrada. GRK-002 (projeto plano): integrada, corrigida por Claude.
- Cinema v1.1 a v1.4 (menu, launcher): escritas por Claude diretamente.
- GRK-003 (captura de app + sobreposicao VR nao focalizavel): entregue pelo Grok, revisado e INTEGRADO por Claude na v1.6 com correcoes: catch sem underscore (Kotlin 1.9), setDefaultBufferSize na SurfaceTexture, VirtualDisplay.setSurface ao recriar o contexto GL, calibracao salva do visor carregada na sobreposicao, menu compacto (Recentrar/Parar) em vez do menu de video, notificacao so com acao Parar, ajustes do Cinema persistidos (CinemaSettings). Relatorio do Grok: capture_RELATORIO.md.

## Problemas conhecidos / observacoes
- v1.6.1: no RE4 uma imagem fraca e estatica do jogo real aparecia por baixo da tela VR (sobreposicao translucida). Correcao: janela PixelFormat.OPAQUE, alpha 1, sem FLAG_NOT_TOUCHABLE e canal alfa fixo em 1 (glColorMask). AGUARDANDO confirmacao no aparelho.
- BUG real (RE4): com a VR visivel, os botoes do sistema (Inicio/Recentes/Voltar) abriam a tela do sistema por BAIXO da sobreposicao, que a cobria e bloqueava o toque (Android 12+ bloqueia toque atraves de janela opaca de outro app). Correcao v1.6.2: Ocultar/Restaurar VR sem encerrar a captura + OCULTACAO AUTOMATICA quando o jogo deixa de ficar visivel (MediaProjection.Callback.onCapturedContentVisibilityChanged, Android 14+), com trava anti-oscilacao. Restaurar: botao flutuante "VR" e acao na notificacao. Mostra 6 avisos de diagnostico (toast) com a visibilidade do jogo. Plano B se a visibilidade nao funcionar como esperado: Acesso de uso (UsageStats) ou servico de acessibilidade.
- Decisao do proprietario: "Ocultar VR" fica SO no menu de olhar (nao no painel lateral). "Parar/Encerrar" saiu do menu de olhar (sai-se pelos Recentes); fica a acao "Encerrar" na notificacao como seguranca.
- Leve entortamento ao olhar para cima/baixo (a tela so curva na horizontal). Candidato: curvatura vertical.
- Launcher abre direto ao iniciar o app; pastas de videos e organizacao do Cinema sao melhorias planejadas.
- Sem correcao de distorcao de lente por padrao (k1/k2 ajustaveis manualmente).
- APKs de teste nao tem assinatura fixa: desinstalar o app antigo antes de instalar o novo.
- Menu pelo olhar nao funciona com "Rastrear cabeca" desligado.
- Codigo nao e compilado localmente por Claude; a compilacao real e a do GitHub Actions.

## Decisoes de design (v1.7+)
- Formatos de tela, valem para Cinema E Jogo: Curvada (atual), Plana compacta (jogo inteiro a frente, sem virar a cabeca), Cinema grande (plana 16:9 grande). Sao so combinacoes de curvatura/tamanho/distancia (sem mexer no motor). Conteudo nunca e deformado.
- Zoom em 4 niveis com previa e Confirmar/Cancelar; presets de distancia (Perto/Centro/Longe) no menu de olhar e no painel.
- Configuracoes separadas para Cinema e Jogo.
- Painel lateral no jogo: segunda janela pequena, tocavel so na propria area, sem foco.

## Proximos passos
1. Testar menu pelo olhar e ajustes do Cinema no visor.
2. Testar a captura (v1.6) no aparelho com um jogo simples; medir latencia e fluidez.
3. Lista de apps/jogos no launcher e abertura em modo Jogo.
4. Profundidade 2D->3D e emuladores (experimental). Assinatura fixa e releases.

## v1.7.0
- Painel lateral extraído para ui_ControlPanel.kt, usado pelo Cinema e pelo Jogo.
- Engrenagem no Modo Jogo, dentro da própria janela VR (sem segunda janela e sem foco). "Ocultar VR" continua só no menu de olhar.
- Tela (distância, tamanho, curvatura) separada por modo; calibração do visor e lente são compartilhadas.
- Assinatura fixa de teste (debug.keystore na raiz).
- Removidos os avisos "jogo visível"; erros da captura agora vão para o log.
- Aguardando: compilação no GitHub Actions e teste no aparelho.
- Próximo (v1.8): menu de olhar, zoom em 4 níveis e formatos de tela.

## v1.8.0
- v1.7.0 validada no aparelho.
- Menu de olhar com páginas: Lentes, Zoom (4 níveis, Confirmar/Cancelar) e Formato. No Cinema, via "Ajustes".
- Formatos: Curvada, Plana compacta, Cinema grande; zoom guardado por formato e por modo (cinema_QuickAdjust.kt).
- Aguardando compilação e teste.

## v1.9.0
- v1.8.0 validada no aparelho; ajuste do FOV resolveu a tela "acompanhando" a cabeça.
- Modos: Sala de TV (padrão em instalação nova), Cinema e Imersivo; Sentado (tela nivelada) / Deitado.
- Painel retrátil com topo fixo (ui_ControlPanel.kt); Restaurar com confirmação.
- Aguardando compilação e teste. Próximo: v1.9.1, guia de primeira abertura.

## v1.9.1
- v1.9.0 validada no aparelho; YouTube funciona pela captura.
- Launcher com abas Cinema (streaming, pastas, vídeos) e Jogos; atalhos adicionados pelo usuário (cinema_AppLibrary.kt).
- Aguardando compilação e teste. Próximo: v1.9.2, guia de primeira abertura.

## v1.9.2
- Launcher: aviso de qual app tocar no seletor do Android; trocar de app pede nova autorização.
- O seletor é obrigatório: a captura precisa ser de app único (tela inteira capturaria a própria VR).
- Lista de apps com ícones; botões do Launcher em largura total; painel com 250dp.
- Guia de primeira abertura passa para a v1.9.3.

## v1.9.3
- Sem aba de Jogos nem favoritos: o botão "Abrir jogo" leva à lista do Android.
- Launcher só de Cinema, com bloco "Abrir streaming"; com pastas, mostra só os vídeos delas.
- Aguardando teste. Próximo: guia de primeira abertura.

## v1.9.4
- v1.9.3 não foi instalada isoladamente; testar junto com a v1.9.4.
- Guia de primeira abertura, botão "Guia de uso" no painel e aviso de jogos (ui_Guide.kt).
- Ideias futuras: profundidade/3D (talvez com IA) e jogo 3D próprio dentro do app (aí o Launcher de jogos pode voltar).
