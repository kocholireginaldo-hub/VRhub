# PROJECT_STATE - VR Hub (Android, VR Box G10 + Galaxy S24 Ultra)

Ultima atualizacao: v1.3.0 (Cinema com menu pelo olhar). Responsavel tecnico: Claude. Executor: Grok. Ponte: proprietaria do projeto.

## Arquitetura (decisoes)
- Kotlin + OpenGL ES 3.0, shaders proprios. Sem Cardboard SDK / Unity (mais flexibilidade para calibracao).
- Repositorio PLANO (todos os arquivos na raiz, sem subpastas). O workflow .github/workflows/build.yml copia *.kt, AndroidManifest.xml e app.build.gradle.kts para a estrutura Gradle e roda `gradle assembleDebug` (Gradle 8.7, JDK 17, AGP 8.5.x). APK fica em Actions > Build APK > Artifacts.
- Janelas dos olhos desenhadas por shader SDF (circulo / retangulo arredondado). Padrao de fabrica = calibracao da proprietaria (janela ~60 mm, retangulo arredondado, separacao 58,5 mm = preset Centro).
- Presets de separacao: Perto 52,5 / Centro 58,5 / Longe 64,5 mm (convertidos em px pela densidade real da tela).
- Cinema: tela virtual por ray casting no fragment shader (sem FBO), plano ou cilindro (curvatura), tamanho em graus, rastreamento 3DoF (GAME_ROTATION_VECTOR), correcao de lente k1/k2 (padrao 0), video via MediaPlayer + SurfaceTexture.
- Menu pelo olhar: olhar para baixo mostra "Menu"; segurar a bolinha ~1,6 s ativa. Itens: barra de progresso, -10s, tocar/pausar, +10s, loop, volume, X.

## REGRA DE ENTRADA (controles)
- Modo Cinema/Launcher: o app consome o controle Bluetooth (A play/pausa, L1/R1 -/+10s, Y recentraliza; volume = volume do sistema).
- Modo Jogo (futuro): o app NAO pode consumir nenhuma tecla. A sobreposicao VR sera nao focalizavel/nao tocavel e o controle vai direto ao jogo.

## Funcionalidades
- Validado no aparelho: estereo + calibracao (v1.0), correcao de centro/camera (v1.0.1), Cinema basico com rastreamento e video (v1.1), tela imensa + curvatura + controle Bluetooth (v1.2).
- Aguardando teste: menu pelo olhar (v1.3), correcao de lente k1/k2, loop.
- Nao implementado: launcher, captura de apps (MediaProjection), jogos/emuladores, profundidade 2D->3D, assinatura fixa do APK, release estavel.

## Tarefas
- GRK-001 (prototipo estereo): integrada. GRK-002 (projeto plano): integrada, corrigida por Claude.
- Cinema v1.1 a v1.3: escritas por Claude diretamente.

## Problemas conhecidos / observacoes
- Leve entortamento ao olhar para cima/baixo (a tela so curva na horizontal). Candidato: curvatura vertical.
- Sem correcao de distorcao de lente por padrao (k1/k2 ajustaveis manualmente).
- APKs de teste nao tem assinatura fixa: desinstalar o app antigo antes de instalar o novo.
- Menu pelo olhar nao funciona com "Rastrear cabeca" desligado.
- Codigo nao e compilado localmente por Claude; a compilacao real e a do GitHub Actions.

## Proximos passos
1. Testar menu pelo olhar e ajustes do Cinema no visor.
2. Launcher em VR (lista de apps/videos reaproveitando o menu pelo olhar).
3. Prototipo de captura de apps (MediaProjection, "um unico app" no Android 14+) com sobreposicao nao focalizavel.
4. Profundidade 2D->3D e emuladores (experimental). Assinatura fixa e releases.
