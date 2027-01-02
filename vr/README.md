# RoomScaner VR — scanner de ambiente para Meta Quest 3/3S

Protótipo APK (OpenXR nativo C++, sem Gradle) que mapeia o ambiente com a
profundidade do headset + a cor das câmeras passthrough e exporta uma nuvem
de pontos 3D colorida. Reaproveita a base do Futebol de Botão VR
(`~/workspace/futebol-botao-vr-apk/`): build com clang do NDK + aapt2 +
zipalign + apksigner, passthrough `XR_FB_passthrough`, assinatura de
protótipo própria fora de qualquer publicação.

> Contexto: o projeto `roomscaner` original (Android sem AR) não foi
> localizado na conta GitHub conectada `rtobiaszd`, então esta versão VR
> nasceu standalone nesta pasta, pronta para versionar quando o repo for
> criado/apontado. Nada foi publicado em loja/Alpha nem no GitHub.

## O que captura de verdade

- **Profundidade do ambiente** via `XR_META_environment_depth` (quando o
  runtime expõe a extensão): provider + swapchain de profundidade, leitura
  GPU→CPU reduzida a 160×160 por olho a ~8 Hz durante a captura,
  desprojeção com o FOV/pose de cada vista e fusão numa grade de voxels
  (2, 3 ou 5 cm, padrão 3 cm) com média de posição e cor. Alcance útil
  filtrado: 0,15–6 m.
- **Cor RGB** via Passthrough Camera API (Horizon OS v74+, Quest 3/3S):
  Camera2 NDK (`ACameraManager`/`AImageReader`, YUV_420_888 até 1280 px),
  escolhendo a câmera passthrough esquerda pelas tags do fabricante
  `com.meta.extra_metadata.camera_source`/`position` quando presentes.
  Cada ponto 3D é colorido amostrando o frame RGB mais recente.
- **Prévia no headset**: nuvem de pontos colorida sobre o passthrough +
  HUD em pt-BR com estado, contagem de pontos e diagnóstico
  (passthrough/profundidade/câmera).
- **Exportação** em três formatos, com nome por data/hora
  (`scan_AAAAMMDD_HHMMSS.*`):
  - `.ply` binário colorido (recomendado — abre no MeshLab/CloudCompare/Blender);
  - `.obj` com cor por vértice (`v x y z r g b`);
  - `.gltf` (glTF 2.0, buffer embutido, primitiva `POINTS` com `COLOR_0`).
  - Pasta: `Android/data/com.rtzd.roomscaner.vr/files/scans/` no Quest
    (acessível por USB/SideQuest). O app também tenta copiar o `.ply` para
    `Download/RoomScanerVR/`, mas o Android costuma bloquear isso sem
    permissão de armazenamento — o caminho garantido é a pasta do app.
    O HUD mostra o nome do arquivo e a contagem de pontos ao exportar.

## Como usar

1. Instale o APK (sideload, abaixo) e abra **RoomScaner VR** no Quest 3/3S
   com o passthrough do sistema ativo.
2. Aceite as permissões pedidas na abertura (câmera do headset/câmera/cena).
   Sem elas o app abre mesmo assim, mas sem cor (pontos cinza) — o HUD avisa.
3. **Gatilho** (qualquer controle): inicia/pausa a captura. Olhe ao redor
   devagar, cobrindo paredes, chão, teto e móveis; ande devagar se quiser
   cobrir mais. A nuvem aparece sobre o ambiente real conforme captura.
4. **A/X**: exporta OBJ+PLY+glTF. **Grip**: limpa a nuvem. **B/Y**: alterna
   o tamanho do voxel (2/3/5 cm, limpa ao trocar). **Clique do analógico**:
   mostra/esconde a prévia.

Dicas de qualidade: ambiente bem iluminado, movimento lento e contínuo,
evitar espelhos/vidros/superfícies muito brilhantes ou escuras (a
profundidade do Quest erra nelas), e repassar pelos mesmos lugares de
ângulos diferentes para preencher falhas.

## Instalação (sideload)

Requer modo desenvolvedor no Quest. Com o headset conectado por USB:

```bash
adb install -r roomscaner-vr.apk
```

Ou arraste o APK no SideQuest. Depois ele aparece em
**Biblioteca → Fontes desconhecidas → RoomScaner VR**.

Para um canal Alpha na loja depois: seria preciso conta de desenvolvedor
Meta, justificar a permissão de câmera do headset na revisão (a loja exige
justificativa específica para `horizonos.permission.HEADSET_CAMERA` desde
o Horizon OS v76) e assinar com a chave de publicação — nada disso foi
feito nesta etapa, por decisão do escopo.

## Build

```bash
bash tools/build-apk.sh   # gera roomscaner-vr.apk assinado (v3)
g++ -std=c++17 -I app/src/main/cpp tests/scan_test.cpp -o /tmp/scan_test && /tmp/scan_test
```

Requer `~/workspace/android-sdk` (platforms/android-34, build-tools/34.0.0,
NDK 23.1.7779620) e `~/workspace/jdk17`, igual à base do futebol de botão.
O loader OpenXR oficial (Khronos, Maven Central) é baixado se faltar e não
é versionado. A chave de protótipo fica em `signing/` (não versionar —
ver `.gitignore`).

Estrutura:

- `app/src/main/cpp/main.cpp` — OpenXR, passthrough, profundidade, câmera, HUD.
- `app/src/main/cpp/scan_core.hpp` — voxels, desprojeção, YUV→RGB e
  exportação (sem dependências de Android; testável no host).
- `tests/scan_test.cpp` — testes host do núcleo.
- `tools/build-apk.sh` — build completo sem Gradle.

## Permissões

| Permissão | Para quê |
|---|---|
| `horizonos.permission.HEADSET_CAMERA` | Passthrough Camera API (cor RGB) |
| `android.permission.CAMERA` | Camera2 (complementar, pedida junto) |
| `com.oculus.permission.USE_SCENE` | Cena do Space Setup (`XR_FB_scene`), se um dia for usada |

Todas são pedidas em runtime via JNI a partir da `NativeActivity`. Nenhum
dado sai do headset: sem rede, sem servidor, sem analytics. Os arquivos
exportados ficam no armazenamento do próprio aparelho.

## Limites honestos

- **Não é fotogrametria.** A "textura" é cor por vértice/voxel (média das
  amostras que caíram naquele voxel). O resultado é uma nuvem de pontos
  colorida detalhada, não uma malha texturizada com UV. Gerar malha a
  partir da nuvem (Poisson etc.) é passo posterior, fora do headset
  (MeshLab/CloudCompare fazem isso bem com o `.ply`).
- **Alinhamento RGB↔profundidade aproximado.** A cor é projetada usando a
  pose da cabeça no instante da captura de profundidade e os intrínsecos
  da câmera quando o sistema os expõe (senão, FOV assumido de ~90°). A
  câmera passthrough fica alguns centímetros fora do centro da cabeça e os
  relógios de profundidade/câmera não são sincronizados por hardware aqui,
  então cores podem vazar perto de bordas de objetos, principalmente de
  perto e com movimento rápido. Movimento lento reduz muito o problema.
- **Profundidade depende do runtime.** Se `XR_META_environment_depth` não
  estiver disponível (headset/sistema antigo), o app entra em **modo só
  RGB**: mostra o passthrough e o diagnóstico no HUD, mas não gera
  geometria nova. A malha da cena `XR_FB_scene` (Space Setup) **não** é
  usada nesta versão — o HUD informa se a extensão existe. Ela seria o
  fallback natural futuro (malha grossa da sala, sem detalhe de objetos).
- **Qualidade depende de luz e movimento.** Pouca luz, superfícies
  reflexivas/transparentes e giros rápidos geram buracos e ruído. O voxel
  de 3 cm equilibra detalhe e ruído; 2 cm detalha mais e acumula mais
  ruído, 5 cm é mais limpo e mais grosso.
- **Sem teste em aparelho ainda.** O APK compila, assina (v3) e passa nos
  testes host, mas câmera/profundidade só se confirmam no Quest 3 real
  (Horizon OS v74+). Os logs `adb logcat -s RoomScanerVR` mostram
  extensões encontradas, câmera escolhida, intrínsecos e quadros de
  profundidade — é o primeiro lugar para olhar se algo não capturar.
- **Loja**: publicar (mesmo em Alpha) exige justificativa da permissão de
  câmera e revisão da Meta; sideload não exige nada disso.
