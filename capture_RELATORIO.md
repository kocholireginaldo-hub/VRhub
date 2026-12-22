# GRK-003 — Relatório técnico: captura de app + sobreposição VR não focalizável

**Classificação de cada item:**  
`comprovado pela documentação` | `com limitações` | `experimental` | `inviável`

Nenhuma afirmação abaixo deriva de teste em aparelho real; todas se baseiam na documentação oficial Android (API 29–34), notas de lançamento e comportamento documentado do MediaProjection / WindowManager.

---

## 1. Android 14+: captura de “um único app” vs tela inteira. A sobreposição aparece na captura? Como evitar o laço de realimentação?

**Classificação: comprovado pela documentação (com limitações práticas)**

- A partir do Android 14 (API 34) o diálogo de consentimento do MediaProjection oferece, por padrão, a escolha entre **“Um único app”** e **“Tela inteira”** (`MediaProjectionConfig.createConfigForUserChoice()`).
- `MediaProjectionConfig.createConfigForDefaultDisplay()` restringe a opção à tela inteira (útil se a UI de escolha de app for indesejada).
- **App único:** o compositor captura apenas o conteúdo da janela do app selecionado. Elementos de sistema (status bar, navigation bar, notificações) e **outras janelas de overlay de outros pacotes** não entram na captura. A sobreposição do VR Hub (TYPE_APPLICATION_OVERLAY do próprio pacote) **não deve** ser incluída quando o usuário escolhe o jogo como app único → laço de realimentação evitado.
- **Tela inteira:** tudo que está no display (incluindo overlays de qualquer app) é capturado. Nesse caso a própria sobreposição VR entraria no frame → laço visual (o usuário veria a captura da captura). Mitigações documentadas/possíveis:
  - Preferir sempre o modo “um único app” quando o alvo é um jogo específico.
  - Se for obrigatório tela inteira: posicionar a overlay fora da área útil (impraticável em tela cheia) ou usar `FLAG_SECURE` na overlay (não resolve o laço; apenas impede captura externa).
  - Alternativa experimental: VirtualDisplay própria do jogo (perde entrada direta do controle — ver item 6).

**Recomendação do protótipo:** `CaptureLauncher.requestCaptureConsent` usa `createConfigForUserChoice()` para que o usuário possa selecionar o jogo e evitar o feedback loop.

---

## 2. Exigências: FGS mediaProjection, permissões, ordem correta, callbacks

**Classificação: comprovado pela documentação**

| Item | Exigência |
|------|-----------|
| Manifest | `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS` (API 33+) |
| `<service>` | `android:foregroundServiceType="mediaProjection"` |
| Ordem (API 34+) | 1) `createScreenCaptureIntent` + `startActivityForResult` 2) no resultado OK → `startForegroundService` 3) **dentro do service** `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` **antes** de `getMediaProjection` 4) `registerCallback` 5) `createVirtualDisplay` |
| Callback | `MediaProjection.Callback.onStop()` deve liberar a VirtualDisplay e encerrar o serviço |
| Token | Em API 34+ o token de consentimento é de uso único; não reutilize o mesmo Intent para um segundo `getMediaProjection` / `createVirtualDisplay` |

O protótipo implementa exatamente essa ordem em `OverlayService` + `CaptureController`.

---

## 3. Conteúdo que bloqueia captura (FLAG_SECURE, DRM)

**Classificação: comprovado pela documentação**

- Janelas com `WindowManager.LayoutParams.FLAG_SECURE` (ou `SurfaceView.setSecure(true)`) aparecem como tela preta / conteúdo omitido na captura MediaProjection.
- Conteúdo protegido por DRM (Widevine L1 em caminhos de hardware, Netflix, alguns jogos com proteção anticheat de tela) também é bloqueado ou substituído por frame preto.
- Comportamento esperado: a VirtualDisplay continua existindo, mas os frames do app protegido chegam vazios. O restante da tela (se modo tela inteira) ou a ausência de conteúdo (modo app único) é o que se observa.
- Não há API pública para contornar FLAG_SECURE / DRM; qualquer tentativa seria violação de política de segurança da plataforma.

---

## 4. A sobreposição não focalizável deixa o controle Bluetooth chegar ao jogo?

**Classificação: comprovado pela documentação (com armadilhas)**

- `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE` faz com que a janela de overlay **não receba foco de teclado/gamepad nem eventos de toque**. O sistema mantém o foco na Activity/app que estava em primeiro plano.
- Controles Bluetooth (HID gamepad / teclado) enviam eventos para a janela com foco. Portanto, em condições normais, o jogo continua recebendo o input.
- **Armadilhas conhecidas:**
  - Se o OverlayService ou a Activity do VR Hub chamar `requestFocus()` / `setFocusable(true)` por engano, o foco pode migrar.
  - Alguns jogos detectam “outro app em overlay” e pausam ou mudam de modo (anti-cheat / proteção de captura). Isso é comportamento do jogo, não da plataforma.
  - Em certos OEMs (Samsung, Xiaomi) gestos de navegação ou “bolhas” podem interagir de forma não documentada com TYPE_APPLICATION_OVERLAY.
  - Se o usuário conceder a captura em modo “tela inteira” e depois abrir o seletor de apps, o foco pode mudar.
  - `FLAG_NOT_TOUCHABLE` impede toques na overlay, mas não impede que o sistema mostre a barra de status / notificações por cima se o usuário as puxar.

O protótipo usa exatamente as flags recomendadas e não solicita foco.

---

## 5. Latência esperada, resolução/FPS, orientação

**Classificação: experimental (valores típicos de documentação e relatos de desenvolvedores; não medidos neste protótipo)**

| Aspecto | Expectativa |
|---------|-------------|
| Latência fim-a-fim | 1–3 frames de composição (~16–50 ms em 60 Hz) + tempo de atualização da SurfaceTexture no GL + um frame de render VR. Típico relatado em apps de screen-share: 30–80 ms. |
| Como medir | 1) Cronômetro visual (piscar um pixel no jogo e no VR) 2) `Choreographer` / timestamps de `SurfaceTexture.getTimestamp()` vs `System.nanoTime()` 3) Systrace / Perfetto com tags de MediaProjection e GL. |
| Resolução VirtualDisplay | O protótipo usa alvo 1920×1080 (limitado ao físico). Para 60 fps estáveis em S24 Ultra recomenda-se não ultrapassar a resolução nativa do display em paisagem. DPI da VD pode ser o real ou um valor fixo (320). |
| FPS | `VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR` sincroniza com a taxa do display. Alvo 60 fps; em aparelhos com 120 Hz o compositor pode entregar 120 se a SurfaceTexture e o GL consumirem a tempo. |
| Orientação | A overlay é criada em tela cheia (MATCH_PARENT). O jogo capturado mantém sua própria orientação. Se o jogo for portrait e o VR Hub landscape, a imagem aparecerá letterboxed / rotacionada conforme o aspect ratio informado a `CinemaScene.videoAspect`. Ajuste `videoAspect` dinamicamente se detectar mudança de tamanho da captura (callback de redimensionamento da VD). |

---

## 6. Alternativas se algo for inviável

**Classificação: experimental / com limitações**

| Cenário | Alternativa | Trade-off |
|---------|-------------|-----------|
| Feedback loop inevitável (só tela inteira disponível) | Capturar apenas um app via User Choice | Requer que o usuário selecione o jogo no diálogo |
| Jogo com FLAG_SECURE / DRM | Não há solução legítima | Conteúdo preto; informar o usuário |
| Controle Bluetooth não chega ao jogo | 1) Verificar flags da overlay 2) Usar `InputManager` / injeção (requer permissões privilegiadas / Accessibility — fora do escopo) | Injeção de input é complexa e frequentemente bloqueada |
| Jogo em VirtualDisplay própria (criar VD e lançar o Activity nela) | Possível via `ActivityOptions.setLaunchDisplayId` | O jogo roda em display virtual → **perde o input direto do Bluetooth HID** (o input vai para o display físico). Seria necessário redirecionar eventos de input — inviável sem privilégios de sistema. |
| Latência alta | Reduzir resolução da VD; usar `SurfaceTexture` com buffer único; evitar cópias extras no GL | Qualidade de imagem menor |
| OEM bloqueia SYSTEM_ALERT_WINDOW em background | Manter o OverlayService como FGS com notificação persistente | Já implementado |

---

## Riscos de compilação / API

- Imports usam apenas Android SDK + `androidx.core` (já presente no `app.build.gradle.kts`).
- `MediaProjectionConfig` e `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` estão guardados por `Build.VERSION.SDK_INT` / `@RequiresApi` onde necessário.
- `VirtualDisplay.setSurface` (API 34+) tem fallback de recriação em versões anteriores.
- `getParcelableExtra(Intent::class.java)` (API 33+) com fallback deprecado.
- Nenhum uso de bibliotecas externas além do que o projeto já depende.
- Possível warning de depreciação de `defaultDisplay` / `getRealMetrics` (API 30+); funcional em minSdk 29.

---

## Roteiro de teste de 8 passos (para o proprietário no aparelho)

1. **Build e instalação**  
   Incluir os três `.kt` + snippet de manifest, compilar no GitHub Actions (ou localmente), instalar no Galaxy S24 Ultra.

2. **Permissão de overlay**  
   Abrir o app → tocar em “Captura VR”. Se a tela de “Exibir sobre outros apps” aparecer, conceder e voltar.

3. **Permissão de notificação (API 33+)**  
   Se o sistema pedir POST_NOTIFICATIONS, conceder.

4. **Consentimento MediaProjection**  
   No diálogo do sistema escolher **“Um único app”** e selecionar o jogo/alvo (ou “Tela inteira” para contraste).

5. **Verificar overlay**  
   A janela VR (dois olhos) deve aparecer em tela cheia. A notificação “VR Hub — captura ativa” deve estar presente.

6. **Input Bluetooth**  
   Com o controle Bluetooth pareado, abrir/iniciar o jogo. Confirmar que o jogo responde aos botões/analógicos **enquanto a overlay está visível**.

7. **Feedback loop e FLAG_SECURE**  
   - Modo app único: a overlay **não** deve aparecer dentro da própria captura.  
   - Abrir um app com FLAG_SECURE (ex.: app bancário) e observar tela preta na captura.  
   - Testar também o modo “tela inteira” e observar se a overlay entra no laço.

8. **Parada e estabilidade**  
   Parar pela notificação ou pelo botão. Confirmar que a overlay some, a notificação some e o jogo continua funcionando. Repetir o fluxo 2–3 vezes para verificar reuso do token (deve solicitar consentimento de novo).

---

**Conclusão do protótipo**  
O fluxo desejado (MediaProjection → Surface do CinemaScene + overlay não focalizável em FGS) é **tecnicamente suportado pela plataforma** nas condições documentadas acima. Os pontos críticos são a ordem startForeground → getMediaProjection, a escolha de “um único app” para evitar feedback, e a preservação do foco para o controle Bluetooth. Limitações reais (FLAG_SECURE, DRM, comportamento de OEM) são inerentes ao Android e não contornáveis de forma legítima.
