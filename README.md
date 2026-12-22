# RoomScan 3D

Scanner espacial **100% offline** para Android desenvolvido em Kotlin e Jetpack Compose para reconstrução em tempo real de ambientes em **Planta Baixa 2D cotada**, **Maquete 3D com texturas reais da câmera** e **exportação Wavefront `.OBJ` + `.MTL` em `.ZIP`**.

Projetado com interface clara e minimalista em português, o aplicativo opera integralmente no dispositivo — **sem necessidade de conexão com a internet, backend ou chaves de API** — adaptando-se automaticamente a aparelhos com **ARCore** ou em **Modo Universal (Câmera + Sensores IMU)** para dispositivos sem suporte a ARCore.

---

## Principais Funcionalidades

- **Modo Dual Automático (ARCore + Modo Universal):**
  - **Com ARCore:** Utiliza planos horizontais e verticais rastreados, Depth API (quando compatível), nuvem de pontos 3D e estimativa de iluminação ambiente.
  - **Sem ARCore (Modo Universal):** Combina CameraX, raycasting visual quadro a quadro (`VideoSpatialMapper`), fluxo óptico radial, giroscópio/vetor de rotação, acelerômetro (detecção de passos) e sensor de luminosidade para funcionar em qualquer aparelho compatível.
- **Lente Ultra-Angular `0.5x` e Padrão `1x`:** Alternância rápida na câmera entre lente ultra-wide (`0.5x`, via zoom mínimo lógico ou câmera física secundária com menor razão focal) e `1x`, ajustando automaticamente os cálculos de FOV horizontal e vertical.
- **Classificação de Terreno & Malha 3D Arquitetônica Progressiva (`ArchitecturalMeshEngine`):**
  - Identifica o tipo de ambiente em primeiro estágio: **Ambiente Interno**, **Corredor**, **Garagem**, **Área com Escada**, **Externo / Terreno**, **Fachada / Prédio** e **Telhado / Terraço**.
  - Detecta e reconstrói elementos estruturais com projeção em perspectiva: **Paredes**, **Quinas (diédricas L/V)**, **Degraus e Escadas**, **Portas / Portões de Garagem**, **Janelas**, **Muretas**, **Telhados**, **Fachadas** e **Pisos/Terrenos**.
  - **Refinamento Progressivo com Fusão Espacial:** Funde segmentos coplanares próximos, exige confirmação multi-quadro antes de consolidar paredes/estruturas e descarta ruídos transitórios para que a malha fique mais limpa e precisa conforme a câmera continua observando o ambiente.
- **Overlay Ao Vivo na Câmera + Mini-Mapa 2D/3D:**
  - Contorno em tempo real da linha de junção piso-parede (`VideoContourOverlay`) com destaque de quinas e aberturas de corredor.
  - Malha wireframe 3D em perspectiva (`Live3DMeshOverlay`) que evolui de *Rascunho* (ciano) para *Refinando* (azul) e *Refinado* (esmeralda).
  - Mini-mapa flutuante com alternância instantânea entre **2D** e **3D isométrico** durante o escaneamento.
- **Visor Completo Pós-Mapeamento (`2D`, `3D`, `Objetos`):**
  - **Planta Baixa 2D:** Com pan/zoom, cotas em metros, portas com arco de abertura, símbolos de escada/quina/janela/mureta e mapa de calor opcional de Wi-Fi.
  - **Maquete 3D Interativa (SceneView / Filament):** Renderização de pisos, paredes texturizadas e estruturas extrudadas, com seleção, ocultação e inspeção individual.
  - **Exportação Padrão CAD/Blender:** Gera pacotes `.ZIP` contendo malhas `.OBJ` com mapeamento UV, arquivo de materiais `.MTL` e texturas `.JPG` recortadas diretamente dos quadros reais da câmera.
- **Telemetria Real de Wi-Fi (Opcional):** Registra amostras reais de RSSI (dBm) e banda quando conectado a uma rede Wi-Fi, exibindo mapa de sinal por cômodo.

---

## Como Funciona o Pipeline de Reconstrução Local

1. **Captura & Pose (`UniversalSensorEngine` / ARCore):**
   Estima posição `(x, y, z)`, guinada (`yaw`), inclinação (`pitch`), contagem de passos e luminosidade ambiente em tempo real.
2. **Raycasting Piso-Parede & Odometria Visual (`VideoSpatialMapper`):**
   Converte cada quadro da câmera em grade compacta, calcula gradientes de Sobel e dispara **11 raios angulares** ao longo do FOV ativo. Um detector por continuidade de região (resistente a rejuntes de piso e sombras) encontra a linha piso-parede, separa cadeias de paredes nas quinas e gera ladrilhos de piso não-convexos (preservando corredores em L) e nuvem de pontos RGB.
3. **Detecção Arquitetônica & Fusão Temporal (`ArchitecturalMeshEngine`):**
   Analisa inclinações diagonais (telhados), periodicidade horizontal em perspectiva (degraus/escadas e portões de garagem), picos verticais com contraste bilateral de luminância (quinas), bordas de contraste fechado (janelas e portas) e aberturas em corredor. Acumuladores espaciais (`PlaneAccumulator` e `StructAccumulator`) fundem observações com ganho amortecido e removem hipóteses não confirmadas.
4. **Sincronização Autoritativa & Persistência (`ScanViewModel` & `ScanRepository`):**
   Sincroniza a malha consolidada com o estado da UI, constrói os cômodos em `LocalRoomBuilder` e persiste projetos + texturas localmente no armazenamento interno do app em JSON (`kotlinx.serialization`).

---

## Arquitetura do Projeto

```text
app/src/main/java/com/example/
├── MainActivity.kt                     # Ponto de entrada edge-to-edge e controle de rotas
├── ai/
│   ├── ArchitecturalMeshEngine.kt      # Classificação de terreno, detectores e fusão da malha 3D
│   ├── VideoSpatialMapper.kt           # Raycasting 11 raios, odometria visual e detecção de quinas
│   ├── Object3DTracker.kt              # Orquestrador ARCore + CameraX + MediaPipe (opcional)
│   ├── LiveSceneAnalyzer.kt            # Análise heurística auxiliar de cena ao vivo
│   └── SurfaceTextureExtractor.kt      # Extração de cor dominante, rugosidade e recorte JPEG
├── data/
│   └── ScanRepository.kt               # Persistência local JSON e diretórios de texturas
├── domain/
│   ├── AutoRoomClassifier.kt           # Agrupamento e inferência de nomes de ambientes
│   └── LocalRoomBuilder.kt             # Montagem métrica de cômodos, paredes, portas e áreas
├── export/
│   └── ObjMeshExporter.kt              # Exportador .OBJ + .MTL + texturas em .ZIP e FileProvider
├── model/
│   └── SpatialModels.kt                # Modelos serializáveis (TerrainType, ObjectCategory, etc.)
├── render3d/
│   └── FurnitureMeshFactory.kt         # Geometria 3D procedural compartilhada (SceneView + .OBJ)
├── sensor/
│   ├── UniversalSensorEngine.kt        # Fusão IMU (rotação, passos, luminosidade e pose)
│   └── WifiMonitor.kt                  # Leitura passiva de RSSI/banda Wi-Fi do sistema
└── ui/
    ├── HomeScreen.kt                   # Tela inicial minimalista com botão Mapear e histórico
    ├── LiveArScanScreen.kt             # Câmera ao vivo, overlays de malha 3D, zoom 0.5x/1x e mini-mapa
    ├── ProjectViewerScreen.kt          # Visor com abas 2D, 3D e lista de estruturas/objetos
    ├── FloorPlan2DCanvas.kt            # Canvas 2D cotado com gestos de zoom e pan
    ├── HouseModel3DView.kt             # Cena 3D interativa completa em Filament/SceneView
    ├── SingleObject3DInspectorScreen.kt# Inspetor 3D isolado com dimensões e exportação individual
    ├── ScanViewModel.kt                # Gerenciamento de estado (StateFlow) e ações do app
    └── theme/                          # Color.kt, Theme.kt e Type.kt (Material Design 3 claro)
```

---

## Stack Técnica

| Tecnologia | Versão / Detalhe | Uso Principal |
| --- | --- | --- |
| **Kotlin & AGP** | Kotlin `2.4.21` · AGP `9.1.1` | Linguagem e sistema de build Gradle Kotlin DSL |
| **SDK Android** | `minSdk = 26` · `targetSdk = 35` · `compileSdk = 37` | Compatibilidade moderna com borda a borda |
| **Jetpack Compose + Material 3** | Compose BOM `2026.06.01` | UI declarativa e canvas 2D customizado |
| **CameraX (`camera2`, `core`, `lifecycle`, `view`)** | `1.5.0` | Captura ao vivo e análise de vídeo em tempo real |
| **ARCore & SceneView** | ARCore `1.48.0` · SceneView `2.3.0` | Rastreamento espacial opcional e renderização 3D |
| **MediaPipe Tasks Vision** | `0.10.21` | Pipeline extensível para detecção neural local |
| **Kotlinx Serialization JSON** | `1.8.0` | Serialização de projetos espaciais salvos |
| **Coroutines & Lifecycle ViewModel** | `1.10.2` / `2.8.7` | Fluxos reativos e processamento assíncrono |

---

## Permissões e Privacidade

O manifesto (`AndroidManifest.xml`) é estritamente offline — **não declara a permissão `INTERNET`**:

- `CAMERA`: Captura de vídeo ao vivo, reconstrução espacial e extração de texturas reais.
- `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` e `ACCESS_WIFI_STATE`: Leitura opcional do sinal Wi-Fi real do ambiente (exigida pelo Android para leitura de SSID/RSSI).
- `<uses-feature android:name="android.hardware.camera.ar" android:required="false" />`: Permite instalação e execução tanto em aparelhos com ARCore quanto em aparelhos sem suporte a ARCore.

Todos os dados, texturas e pacotes `.ZIP` exportados permanecem armazenados localmente no dispositivo.

---

## Como Compilar e Executar

### Requisitos
- Android Studio atualizado (compatível com AGP `9.1.1` e JDK 11+)
- Android SDK `37` instalado
- Dispositivo físico Android (API 26+) com câmera — recomendado para câmera e sensores IMU reais

### Comandos Gradle
```bash
# Compilar APK de debug
./gradlew :app:assembleDebug

# Instalar no dispositivo conectado via ADB
./gradlew :app:installDebug

# Executar testes unitários / Robolectric locais
./gradlew :app:testDebugUnitTest
```

> **Nota sobre detecção de móveis:** O detector neural de móveis encontra-se intencionalmente desativado (`OBJECT_DETECTION_ENABLED = false` em `Object3DTracker.kt`) para priorizar precisão arquitetônica em paredes, quinas, degraus, escadas, corredores, garagens, janelas, portas e telhados. Caso deseje reativá-lo futuramente, adicione o modelo `efficientdet_lite0.tflite` em `app/src/main/assets/` e habilite a flag correspondente.

---

## Guia Rápido de Uso

1. Abra o app e toque em **Mapear**.
2. Conceda a permissão de câmera (e localização, se desejar o mapa de sinal Wi-Fi).
3. Aponte lentamente para o piso e o encontro piso-parede; se o aparelho possuir lente ultra-angular, alterne entre **`0.5x`** e **`1x`** para ampliar o campo de visão.
4. Percorra o ambiente devagar mantendo paredes, quinas, portas, janelas ou degraus em quadro por alguns instantes para que a malha evolua de *Rascunho* para *Refinado*.
5. Se desejar, toque em **Marcar** para registrar manualmente um elemento específico ou toque diretamente sobre a tela para capturar um ponto.
6. Toque em **Finalizar mapeamento** para abrir a **Planta Baixa 2D**, o **Modelo 3D** e exportar o projeto completo (ou cada estrutura individual) em `.ZIP` (`.OBJ` + `.MTL` + `.JPG`).
