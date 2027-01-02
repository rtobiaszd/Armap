// RoomScaner VR - scanner de ambiente para Meta Quest 3/3S (prototipo).
// OpenXR nativo C++ (base do Futebol de Botao VR): passthrough ligado,
// profundidade do ambiente via XR_META_environment_depth, cor via
// Passthrough Camera API (Camera2 NDK), fusao em voxels coloridos e
// exportacao OBJ/PLY/glTF. Sem Gradle, sem servidor, sem custos.
//
// Limites honestos (tambem no README): alinhamento RGB<->profundidade e
// aproximado (pose da cabeca + intrinsecos da camera quando expostos);
// "textura" e cor por vertice/voxel, nao fotogrametria; a malha da cena
// XR_FB_scene nao e usada nesta versao (fallback = modo so RGB com aviso,
// sem geometria nova).
#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_OPENGL_ES
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/window.h>
#include <android_native_app_glue.h>
#include <camera/NdkCameraCaptureSession.h>
#include <camera/NdkCameraDevice.h>
#include <camera/NdkCameraManager.h>
#include <camera/NdkCameraMetadata.h>
#include <camera/NdkCaptureRequest.h>
#include <jni.h>
#include <media/NdkImage.h>
#include <media/NdkImageReader.h>
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <sys/stat.h>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "scan_core.hpp"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RoomScanerVR", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "RoomScanerVR", __VA_ARGS__)

using scan::Color;
using scan::Point;
using scan::Quat;
using scan::Vec3;

namespace {

double nowSec() {
  using namespace std::chrono;
  return duration_cast<duration<double>>(steady_clock::now().time_since_epoch()).count();
}
bool xrOk(XrResult r, const char* what) {
  if (XR_SUCCEEDED(r)) return true;
  LOGE("%s falhou: %d", what, (int)r);
  return false;
}

// ---- XR_META_environment_depth (headers locais sao antigos; structs da
// especificacao Khronos, extensao 291) ------------------------------------
constexpr XrStructureType kTypeDepthProviderCreate =
    (XrStructureType)1000291000;
constexpr XrStructureType kTypeDepthSwapchainCreate =
    (XrStructureType)1000291001;
constexpr XrStructureType kTypeDepthSwapchainState =
    (XrStructureType)1000291002;
constexpr XrStructureType kTypeDepthImageAcquire =
    (XrStructureType)1000291003;
constexpr XrStructureType kTypeDepthImageView = (XrStructureType)1000291004;
constexpr XrStructureType kTypeDepthImage = (XrStructureType)1000291005;
constexpr XrStructureType kTypeDepthSystemProps = (XrStructureType)1000291007;
XR_DEFINE_HANDLE(XrEnvironmentDepthProviderMETA);
XR_DEFINE_HANDLE(XrEnvironmentDepthSwapchainMETA);
struct DepthProviderCreateInfo {
  XrStructureType type; const void* next; XrFlags64 createFlags;
};
struct DepthSwapchainCreateInfo {
  XrStructureType type; const void* next; XrFlags64 createFlags;
};
struct DepthSwapchainState {
  XrStructureType type; const void* next; uint32_t width; uint32_t height;
};
struct DepthImageAcquireInfo {
  XrStructureType type; const void* next; XrSpace space; XrTime displayTime;
};
struct DepthImageView {
  XrStructureType type; const void* next; XrFovf fov; XrPosef pose;
};
struct DepthImage {
  XrStructureType type; const void* next; uint32_t swapchainIndex;
  float nearZ; float farZ; DepthImageView views[2];
};
struct DepthSystemProps {
  XrStructureType type; const void* next; XrBool32 supportsEnvironmentDepth;
};
typedef XrResult (*PFN_createDepthProvider)(XrSession, const DepthProviderCreateInfo*,
                                            XrEnvironmentDepthProviderMETA*);
typedef XrResult (*PFN_destroyDepthProvider)(XrEnvironmentDepthProviderMETA);
typedef XrResult (*PFN_startStopDepthProvider)(XrEnvironmentDepthProviderMETA);
typedef XrResult (*PFN_createDepthSwapchain)(XrEnvironmentDepthProviderMETA,
                                             const DepthSwapchainCreateInfo*,
                                             XrEnvironmentDepthSwapchainMETA*);
typedef XrResult (*PFN_destroyDepthSwapchain)(XrEnvironmentDepthSwapchainMETA);
typedef XrResult (*PFN_enumDepthImages)(XrEnvironmentDepthSwapchainMETA, uint32_t,
                                        uint32_t*, XrSwapchainImageBaseHeader*);
typedef XrResult (*PFN_depthSwapchainState)(XrEnvironmentDepthSwapchainMETA,
                                            DepthSwapchainState*);
typedef XrResult (*PFN_acquireDepthImage)(XrEnvironmentDepthProviderMETA,
                                          const DepthImageAcquireInfo*, DepthImage*);

// ---- Matrizes --------------------------------------------------------------
struct Mat4 { float m[16]; };
Mat4 matIdentity() { Mat4 r{}; r.m[0] = r.m[5] = r.m[10] = r.m[15] = 1; return r; }
Mat4 matMul(const Mat4& a, const Mat4& b) {
  Mat4 r{};
  for (int c = 0; c < 4; c++)
    for (int row = 0; row < 4; row++) {
      float s = 0;
      for (int k = 0; k < 4; k++) s += a.m[k * 4 + row] * b.m[c * 4 + k];
      r.m[c * 4 + row] = s;
    }
  return r;
}
Mat4 projectionFromFov(XrFovf fov, float nearZ, float farZ) {
  float tanL = std::tan(fov.angleLeft), tanR = std::tan(fov.angleRight);
  float tanU = std::tan(fov.angleUp), tanD = std::tan(fov.angleDown);
  Mat4 m{};
  m.m[0] = 2.0f / (tanR - tanL);
  m.m[5] = 2.0f / (tanU - tanD);
  m.m[8] = (tanR + tanL) / (tanR - tanL);
  m.m[9] = (tanU + tanD) / (tanU - tanD);
  m.m[10] = -(farZ + nearZ) / (farZ - nearZ);
  m.m[11] = -1.0f;
  m.m[14] = -2.0f * farZ * nearZ / (farZ - nearZ);
  return m;
}
Mat4 viewFromPose(const XrPosef& pose) {
  float x = pose.orientation.x, y = pose.orientation.y, z = pose.orientation.z,
        w = pose.orientation.w;
  Vec3 cx{1 - 2 * (y * y + z * z), 2 * (x * y + z * w), 2 * (x * z - y * w)};
  Vec3 cy{2 * (x * y - z * w), 1 - 2 * (x * x + z * z), 2 * (y * z + x * w)};
  Vec3 cz{2 * (x * z + y * w), 2 * (y * z - x * w), 1 - 2 * (x * x + y * y)};
  Vec3 t{pose.position.x, pose.position.y, pose.position.z};
  Mat4 m = matIdentity();
  m.m[0] = cx.x; m.m[1] = cy.x; m.m[2] = cz.x;
  m.m[4] = cx.y; m.m[5] = cy.y; m.m[6] = cz.y;
  m.m[8] = cx.z; m.m[9] = cy.z; m.m[10] = cz.z;
  m.m[12] = -scan::dot(cx, t); m.m[13] = -scan::dot(cy, t); m.m[14] = -scan::dot(cz, t);
  return m;
}
Quat toQuat(const XrQuaternionf& q) { return {q.x, q.y, q.z, q.w}; }

// ---- Fonte 3x5 (mesma do Futebol de Botao VR) ------------------------------
const uint16_t* glyphFor(char ch) {
  struct Entry { char ch; uint16_t bits; };
  static const Entry kFont[] = {
      {'A',0b010101111101101},{'B',0b110101110101110},{'C',0b011100100100011},
      {'D',0b110101101101110},{'E',0b111100110100111},{'F',0b111100110100100},
      {'G',0b011100101101011},{'H',0b101101111101101},{'I',0b111010010010111},
      {'J',0b001001001101010},{'K',0b101110100110101},{'L',0b100100100100111},
      {'M',0b101111111101101},{'N',0b101111111111101},{'O',0b010101101101010},
      {'P',0b110101110100100},{'Q',0b010101101110011},{'R',0b110101110101101},
      {'S',0b011100010001110},{'T',0b111010010010010},{'U',0b101101101101111},
      {'V',0b101101101101010},{'W',0b101101111111101},{'X',0b101101010101101},
      {'Y',0b101101010010010},{'Z',0b111001010100111},
      {'0',0b111101101101111},{'1',0b010110010010111},{'2',0b110001010100111},
      {'3',0b110001010001110},{'4',0b101101111001001},{'5',0b111100110001110},
      {'6',0b011100110101010},{'7',0b111001010010010},{'8',0b010101010101010},
      {'9',0b010101011001110},
      {' ',0},{'.',0b000000000000010},{':',0b000010000010000},
      {'-',0b000000111000000},{'+',0b000010111010000},{'/',0b001001010100100},
      {'(',0b001010010010001},{')',0b100010010010100},{'!',0b010010010000010},
      {'%',0b101001010100101},{'\'',0b010010000000000},{'?',0b110001010000010},
      {'=',0b000111000111000},{'<',0b001010100010001},{'>',0b100010001010100},
      {'_',0b000000000000111},
  };
  if (ch >= 'a' && ch <= 'z') ch = ch - 'a' + 'A';
  for (auto& e : kFont) if (e.ch == ch) return &e.bits;
  return nullptr;
}

// ---- Estado do app ---------------------------------------------------------
struct RgbFrame {
  std::mutex mutex;
  std::vector<uint8_t> rgb;  // w*h*3, reduzido
  int w = 0, h = 0;
  int srcW = 0, srcH = 0;
  double timeSec = 0;
  // Intrinsecos da camera (pixels do frame original), se expostos.
  bool hasIntrinsics = false;
  float fx = 0, fy = 0, cx = 0, cy = 0;
};

struct App {
  scan::VoxelGrid grid{0.03f};
  bool capturing = false;
  bool showPoints = true;
  int voxelIdx = 1;  // 0.02 / 0.03 / 0.05
  std::string status = "OLHE AO REDOR DEVAGAR";
  std::string exportMsg;
  double exportMsgUntil = 0;
  // Diagnostico p/ HUD
  bool passthroughOk = false;
  bool depthExt = false, depthOk = false;
  bool sceneExt = false;
  std::string cameraStatus = "CAMERA: AGUARDANDO PERMISSAO";
  long depthFrames = 0, rgbFrames = 0, pointsAdded = 0;
  std::string exportDir;      // .../Android/data/com.rtzd.roomscaner.vr/files/scans
  RgbFrame rgb;
  std::vector<Point> preview; // cache p/ render (atualiza 2x/s ou ao mudar)
  double previewAt = 0;
  size_t previewCount = SIZE_MAX;
};

struct HandInput {
  bool triggerPressed = false, gripPressed = false;
  bool primaryPressed = false, secondaryPressed = false, thumbPressed = false;
};

// ---- JNI: permissoes e pasta externa do app --------------------------------
struct JniEnv {
  JNIEnv* env = nullptr;
  bool attached = false;
  JavaVM* vm = nullptr;
  explicit JniEnv(JavaVM* v) : vm(v) {
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) {
      if (vm->AttachCurrentThread(&env, nullptr) == JNI_OK) attached = true;
    }
  }
  ~JniEnv() { if (attached) vm->DetachCurrentThread(); }
};

void requestPermissions(android_app* app) {
  JniEnv j(app->activity->vm);
  if (!j.env) return;
  JNIEnv* env = j.env;
  jobject activity = app->activity->clazz;
  jclass cls = env->GetObjectClass(activity);
  jmethodID req = env->GetMethodID(cls, "requestPermissions",
                                   "([Ljava/lang/String;I)V");
  jclass strCls = env->FindClass("java/lang/String");
  if (!req || !strCls) { LOGE("requestPermissions nao encontrado"); return; }
  const char* perms[] = {"horizonos.permission.HEADSET_CAMERA",
                         "android.permission.CAMERA",
                         "com.oculus.permission.USE_SCENE"};
  jobjectArray arr = env->NewObjectArray(3, strCls, nullptr);
  for (int i = 0; i < 3; i++)
    env->SetObjectArrayElement(arr, i, env->NewStringUTF(perms[i]));
  env->CallVoidMethod(activity, req, arr, 42);
  if (env->ExceptionCheck()) { env->ExceptionClear(); LOGE("requestPermissions excecao"); }
  LOGI("Permissoes solicitadas (HEADSET_CAMERA/CAMERA/USE_SCENE)");
}

bool permissionGranted(android_app* app, const char* perm) {
  JniEnv j(app->activity->vm);
  if (!j.env) return false;
  JNIEnv* env = j.env;
  jobject activity = app->activity->clazz;
  jclass cls = env->GetObjectClass(activity);
  jmethodID check = env->GetMethodID(cls, "checkSelfPermission",
                                     "(Ljava/lang/String;)I");
  if (!check) return false;
  jint r = env->CallIntMethod(activity, check, env->NewStringUTF(perm));
  if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
  return r == 0;  // PERMISSION_GRANTED
}

std::string externalFilesDir(android_app* app) {
  JniEnv j(app->activity->vm);
  if (!j.env) return "";
  JNIEnv* env = j.env;
  jobject activity = app->activity->clazz;
  jclass cls = env->GetObjectClass(activity);
  jmethodID getDir = env->GetMethodID(cls, "getExternalFilesDir",
                                      "(Ljava/lang/String;)Ljava/io/File;");
  if (!getDir) return "";
  jobject file = env->CallObjectMethod(activity, getDir, nullptr);
  if (!file || env->ExceptionCheck()) { env->ExceptionClear(); return ""; }
  jclass fileCls = env->GetObjectClass(file);
  jmethodID getPath = env->GetMethodID(fileCls, "getAbsolutePath",
                                       "()Ljava/lang/String;");
  jstring s = (jstring)env->CallObjectMethod(file, getPath);
  if (!s) return "";
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out = c ? c : "";
  if (c) env->ReleaseStringUTFChars(s, c);
  return out;
}

// ---- Camera passthrough via Camera2 NDK ------------------------------------
// Tags do fabricante Meta (documentadas): fonte da camera e posicao.
constexpr uint32_t kTagCameraSource = 0x80004d00;  // 0 = RGB passthrough
constexpr uint32_t kTagCameraPosition = 0x80004d01;  // 0 esquerda, 1 direita

struct Camera {
  App* app = nullptr;
  ACameraManager* manager = nullptr;
  ACameraDevice* device = nullptr;
  ACameraCaptureSession* session = nullptr;
  AImageReader* reader = nullptr;
  ANativeWindow* window = nullptr;
  ACaptureSessionOutput* output = nullptr;
  ACaptureSessionOutputContainer* container = nullptr;
  ACaptureRequest* request = nullptr;
  ACameraOutputTarget* target = nullptr;
  bool running = false;
  std::string id;
  int width = 0, height = 0;

  static void onImage(void* ctx, AImageReader* reader) {
    Camera* cam = (Camera*)ctx;
    AImage* image = nullptr;
    if (AImageReader_acquireLatestImage(reader, &image) != AMEDIA_OK || !image)
      return;
    int32_t w = 0, h = 0, format = 0;
    AImage_getWidth(image, &w);
    AImage_getHeight(image, &h);
    AImage_getFormat(image, &format);
    // YUV_420_888 = 35. Reduz para no maximo 640 px de largura.
    int step = 1;
    while (w / step > 640) step *= 2;
    int ow = w / step, oh = h / step;
    uint8_t *yPlane = nullptr, *uPlane = nullptr, *vPlane = nullptr;
    int yLen = 0, uLen = 0, vLen = 0, yStride = 0, uStride = 0, vStride = 0;
    int uPix = 1, vPix = 1;
    bool ok = format == 35 &&
        AImage_getPlaneData(image, 0, &yPlane, &yLen) == AMEDIA_OK &&
        AImage_getPlaneData(image, 1, &uPlane, &uLen) == AMEDIA_OK &&
        AImage_getPlaneData(image, 2, &vPlane, &vLen) == AMEDIA_OK &&
        AImage_getPlaneRowStride(image, 0, &yStride) == AMEDIA_OK &&
        AImage_getPlaneRowStride(image, 1, &uStride) == AMEDIA_OK &&
        AImage_getPlaneRowStride(image, 2, &vStride) == AMEDIA_OK;
    if (ok) {
      AImage_getPlanePixelStride(image, 1, &uPix);
      AImage_getPlanePixelStride(image, 2, &vPix);
      std::vector<uint8_t> rgb((size_t)ow * oh * 3);
      for (int oy = 0; oy < oh; oy++) {
        int sy = oy * step;
        for (int ox = 0; ox < ow; ox++) {
          int sx = ox * step;
          int yy = yPlane[sy * yStride + sx];
          int uu = uPlane[(sy / 2) * uStride + (sx / 2) * uPix];
          int vv = vPlane[(sy / 2) * vStride + (sx / 2) * vPix];
          Color c = scan::yuvToRgb(yy, uu, vv);
          size_t o = ((size_t)oy * ow + ox) * 3;
          rgb[o] = c.r; rgb[o + 1] = c.g; rgb[o + 2] = c.b;
        }
      }
      std::lock_guard<std::mutex> lock(cam->app->rgb.mutex);
      cam->app->rgb.rgb = std::move(rgb);
      cam->app->rgb.w = ow; cam->app->rgb.h = oh;
      cam->app->rgb.srcW = w; cam->app->rgb.srcH = h;
      cam->app->rgb.timeSec = nowSec();
      cam->app->rgbFrames++;
    }
    AImage_delete(image);
  }
  static void onDisconnected(void*, ACameraDevice*) { LOGE("Camera desconectada"); }
  static void onError(void*, ACameraDevice*, int err) {
    LOGE("Camera erro %d", err);
  }
  static void onSessionClosed(void*, ACameraCaptureSession*) {}
  static void onSessionReady(void*, ACameraCaptureSession*) {}
  static void onSessionActive(void*, ACameraCaptureSession*) {
    LOGI("Sessao de camera ativa");
  }

  // Tenta abrir a camera passthrough esquerda (ou a primeira exposta).
  // Retorna false sem derrubar o app: HUD avisa e segue sem cor.
  bool start() {
    if (running) return true;
    if (!manager) manager = ACameraManager_create();
    if (!manager) { app->cameraStatus = "CAMERA: SEM ACESSO"; return false; }
    ACameraIdList* list = nullptr;
    if (ACameraManager_getCameraIdList(manager, &list) != ACAMERA_OK || !list ||
        list->numCameras == 0) {
      app->cameraStatus = "CAMERA: NENHUMA EXPOSTA (SEM COR)";
      LOGI("Nenhuma camera exposta pelo sistema");
      if (list) ACameraManager_deleteCameraIdList(list);
      return false;
    }
    struct Cand { std::string id; int position; bool isPassthrough; };
    std::vector<Cand> cands;
    for (int i = 0; i < list->numCameras; i++) {
      const char* cid = list->cameraIds[i];
      ACameraMetadata* meta = nullptr;
      Cand cand{cid, 99, false};
      if (ACameraManager_getCameraCharacteristics(manager, cid, &meta) ==
              ACAMERA_OK && meta) {
        ACameraMetadata_const_entry e{};
        if (ACameraMetadata_getConstEntry(meta, kTagCameraSource, &e) ==
                ACAMERA_OK && e.count > 0 && e.data.i32[0] == 0)
          cand.isPassthrough = true;
        if (ACameraMetadata_getConstEntry(meta, kTagCameraPosition, &e) ==
                ACAMERA_OK && e.count > 0)
          cand.position = e.data.i32[0];
        LOGI("Camera %s passthrough=%d pos=%d", cid, (int)cand.isPassthrough,
             cand.position);
        ACameraMetadata_free(meta);
      }
      cands.push_back(cand);
    }
    ACameraManager_deleteCameraIdList(list);
    // Prefere passthrough esquerda; senao qualquer passthrough; senao a 1a.
    const Cand* chosen = nullptr;
    for (auto& c : cands)
      if (c.isPassthrough && c.position == 0) chosen = &c;
    if (!chosen)
      for (auto& c : cands)
        if (c.isPassthrough) { chosen = &c; break; }
    if (!chosen) chosen = &cands[0];
    id = chosen->id;

    // Caracteristicas: resolucao YUV <=1280 e intrinsecos.
    ACameraMetadata* meta = nullptr;
    width = 1280; height = 960;
    if (ACameraManager_getCameraCharacteristics(manager, id.c_str(), &meta) ==
            ACAMERA_OK && meta) {
      ACameraMetadata_const_entry e{};
      if (ACameraMetadata_getConstEntry(
              meta, ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS, &e) ==
          ACAMERA_OK) {
        int bestArea = 0;
        for (uint32_t i = 0; i + 3 < e.count; i += 4) {
          int fmt = e.data.i32[i], w = e.data.i32[i + 1], h = e.data.i32[i + 2];
          int input = e.data.i32[i + 3];
          if (fmt == 35 && input == 0 && w <= 1280 && w * h > bestArea) {
            bestArea = w * h; width = w; height = h;
          }
        }
      }
      if (ACameraMetadata_getConstEntry(meta, ACAMERA_LENS_INTRINSIC_CALIBRATION,
                                        &e) == ACAMERA_OK && e.count >= 4) {
        std::lock_guard<std::mutex> lock(app->rgb.mutex);
        app->rgb.hasIntrinsics = true;
        app->rgb.fx = e.data.f[0]; app->rgb.fy = e.data.f[1];
        app->rgb.cx = e.data.f[2]; app->rgb.cy = e.data.f[3];
        LOGI("Intrinsecos fx=%.1f fy=%.1f cx=%.1f cy=%.1f", app->rgb.fx,
             app->rgb.fy, app->rgb.cx, app->rgb.cy);
      }
      ACameraMetadata_free(meta);
    }
    LOGI("Abrindo camera %s %dx%d YUV", id.c_str(), width, height);

    if (AImageReader_new(width, height, 35, 4, &reader) != AMEDIA_OK || !reader) {
      app->cameraStatus = "CAMERA: FALHA NO LEITOR (SEM COR)";
      return false;
    }
    AImageReader_ImageListener listener{this, &Camera::onImage};
    AImageReader_setImageListener(reader, &listener);
    if (AImageReader_getWindow(reader, &window) != AMEDIA_OK || !window)
      return false;
    ACameraDevice_StateCallbacks devCb{this, &Camera::onDisconnected,
                                       &Camera::onError};
    camera_status_t st = ACameraManager_openCamera(manager, id.c_str(), &devCb,
                                                   &device);
    if (st != ACAMERA_OK || !device) {
      app->cameraStatus = "CAMERA: PERMISSAO NEGADA (SEM COR)";
      LOGE("openCamera falhou: %d", (int)st);
      return false;
    }
    if (ACaptureSessionOutputContainer_create(&container) != ACAMERA_OK ||
        ACaptureSessionOutput_create(window, &output) != ACAMERA_OK ||
        ACaptureSessionOutputContainer_add(container, output) != ACAMERA_OK) {
      app->cameraStatus = "CAMERA: FALHA NA SESSAO (SEM COR)";
      return false;
    }
    ACameraCaptureSession_stateCallbacks sesCb{
        this, &Camera::onSessionClosed, &Camera::onSessionReady,
        &Camera::onSessionActive};
    if (ACameraDevice_createCaptureSession(device, container, &sesCb, &session) !=
            ACAMERA_OK || !session) {
      app->cameraStatus = "CAMERA: FALHA NA SESSAO (SEM COR)";
      return false;
    }
    if (ACameraDevice_createCaptureRequest(device, TEMPLATE_PREVIEW, &request) !=
            ACAMERA_OK ||
        ACameraOutputTarget_create(window, &target) != ACAMERA_OK ||
        ACaptureRequest_addTarget(request, target) != ACAMERA_OK ||
        ACameraCaptureSession_setRepeatingRequest(session, nullptr, 1, &request,
                                                  nullptr) != ACAMERA_OK) {
      app->cameraStatus = "CAMERA: FALHA NA CAPTURA (SEM COR)";
      return false;
    }
    running = true;
    char buf[96];
    std::snprintf(buf, sizeof(buf), "CAMERA: OK %dx%d", width, height);
    app->cameraStatus = buf;
    LOGI("Camera passthrough rodando");
    return true;
  }

  void stop() {
    if (session) { ACameraCaptureSession_stopRepeating(session); }
    if (request) ACaptureRequest_free(request);
    if (target) ACameraOutputTarget_free(target);
    if (session) ACameraCaptureSession_close(session);
    if (device) ACameraDevice_close(device);
    if (output) ACaptureSessionOutput_free(output);
    if (container) ACaptureSessionOutputContainer_free(container);
    if (reader) AImageReader_delete(reader);
    if (manager) ACameraManager_delete(manager);
    running = false;
  }
};

// ---- Render simples: pontos coloridos + quads (painel/texto) ---------------
struct Renderer {
  GLuint program = 0, vbo = 0;
  GLint locVp = -1, locPointSize = -1;
  bool init() {
    const char* vs =
        "#version 300 es\n"
        "layout(location=0) in vec3 aPos;\n"
        "layout(location=1) in vec3 aColor;\n"
        "uniform mat4 uVp; uniform float uPointSize;\n"
        "out vec3 vColor;\n"
        "void main(){ vColor=aColor; vec4 p=uVp*vec4(aPos,1.0);"
        " gl_Position=p; gl_PointSize=uPointSize/max(p.w,0.1); }\n";
    const char* fs =
        "#version 300 es\nprecision mediump float;\n"
        "in vec3 vColor; out vec4 o;\n"
        "void main(){ o=vec4(vColor,1.0); }\n";
    auto compile = [](GLenum type, const char* src) {
      GLuint s = glCreateShader(type);
      glShaderSource(s, 1, &src, nullptr);
      glCompileShader(s);
      GLint ok = 0; glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
      if (!ok) {
        char log[512]; glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        LOGE("Shader: %s", log);
      }
      return s;
    };
    program = glCreateProgram();
    glAttachShader(program, compile(GL_VERTEX_SHADER, vs));
    glAttachShader(program, compile(GL_FRAGMENT_SHADER, fs));
    glLinkProgram(program);
    GLint ok = 0; glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) { LOGE("Link do programa falhou"); return false; }
    locVp = glGetUniformLocation(program, "uVp");
    locPointSize = glGetUniformLocation(program, "uPointSize");
    glGenBuffers(1, &vbo);
    return true;
  }
  // verts: xyz+rgb intercalados
  void draw(const std::vector<float>& verts, GLenum mode, const Mat4& vp,
            float pointSize = 0) {
    if (verts.empty()) return;
    glUseProgram(program);
    glUniformMatrix4fv(locVp, 1, GL_FALSE, vp.m);
    glUniform1f(locPointSize, pointSize);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(GL_ARRAY_BUFFER, verts.size() * sizeof(float), verts.data(),
                 GL_STREAM_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 24, (void*)0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 24, (void*)12);
    glDrawArrays(mode, 0, (GLsizei)(verts.size() / 6));
    glDisableVertexAttribArray(0);
    glDisableVertexAttribArray(1);
  }
};

void pushVert(std::vector<float>& v, Vec3 p, Color c) {
  v.insert(v.end(), {p.x, p.y, p.z, c.r / 255.0f, c.g / 255.0f, c.b / 255.0f});
}
void pushQuad(std::vector<float>& v, Vec3 a, Vec3 b, Vec3 c, Vec3 d, Color col) {
  pushVert(v, a, col); pushVert(v, b, col); pushVert(v, c, col);
  pushVert(v, a, col); pushVert(v, c, col); pushVert(v, d, col);
}
// Texto no plano definido por origem + eixos right/up (metros).
void pushText(std::vector<float>& v, const std::string& s, Vec3 origin,
              Vec3 right, Vec3 up, float charH, Color col) {
  float px = charH / 5.0f, charW = px * 4.0f;
  for (size_t i = 0; i < s.size(); i++) {
    const uint16_t* glyph = glyphFor(s[i]);
    if (!glyph) continue;
    for (int row = 0; row < 5; row++)
      for (int colI = 0; colI < 3; colI++) {
        if (!((*glyph >> (14 - (row * 3 + colI))) & 1)) continue;
        float x = i * charW + colI * px;
        float y = charH - (row + 1) * px;
        Vec3 a = origin + right * x + up * y;
        pushQuad(v, a, a + right * px, a + right * px + up * px, a + up * px, col);
      }
  }
}
float textWidth(const std::string& s, float charH) {
  return s.empty() ? 0 : (charH / 5.0f) * (4.0f * (float)s.size() - 1.0f);
}

// ---- Exportacao -------------------------------------------------------------
bool copyFile(const std::string& from, const std::string& to) {
  FILE* in = std::fopen(from.c_str(), "rb");
  if (!in) return false;
  FILE* out = std::fopen(to.c_str(), "wb");
  if (!out) { std::fclose(in); return false; }
  char buf[8192]; size_t n;
  while ((n = std::fread(buf, 1, sizeof(buf), in)) > 0) std::fwrite(buf, 1, n, out);
  std::fclose(in);
  return std::fclose(out) == 0;
}

void exportScan(App& app) {
  std::vector<Point> pts = app.grid.points();
  if (pts.empty()) {
    app.exportMsg = "NADA PARA EXPORTAR - CAPTURE ANTES";
    app.exportMsgUntil = nowSec() + 4;
    return;
  }
  std::string dir = app.exportDir;
  if (dir.empty()) dir = "/sdcard/Android/data/com.rtzd.roomscaner.vr/files/scans";
  mkdir(dir.c_str(), 0775);
  std::time_t t = std::time(nullptr);
  char stamp[32];
  std::strftime(stamp, sizeof(stamp), "%Y%m%d_%H%M%S", std::localtime(&t));
  std::string base = dir + "/scan_" + stamp;
  bool okObj = scan::writeObj(base + ".obj", pts);
  bool okPly = scan::writePly(base + ".ply", pts);
  bool okGltf = scan::writeGltf(base + ".gltf", pts);
  // Copia extra p/ Download se o sistema deixar (geralmente bloqueado sem
  // permissao de armazenamento; a pasta do app e o caminho garantido).
  mkdir("/sdcard/Download/RoomScanerVR", 0775);
  copyFile(base + ".ply", "/sdcard/Download/RoomScanerVR/scan_" +
                              std::string(stamp) + ".ply");
  char msg[160];
  std::snprintf(msg, sizeof(msg), "EXPORTADO %zu PONTOS: SCAN_%s.%s", pts.size(),
                stamp, okPly ? "PLY" : (okObj ? "OBJ" : "GLTF"));
  app.exportMsg = (okObj || okPly || okGltf) ? msg : "FALHA AO EXPORTAR";
  app.exportMsgUntil = nowSec() + 8;
  LOGI("Exportacao obj=%d ply=%d gltf=%d em %s (%zu pontos)", okObj, okPly,
       okGltf, base.c_str(), pts.size());
}

// Cor aproximada de um ponto do mundo no frame RGB mais recente.
// Alinhamento aproximado: projeta usando a pose da cabeca no instante da
// captura de profundidade e os intrinsecos da camera (se expostos); a
// camera passthrough fica alguns cm fora do centro da cabeca, entao cores
// perto de bordas de objetos podem vazar. Documentado no README.
Color sampleColor(App& app, Vec3 world, Vec3 headPos, Quat headQuat) {
  std::lock_guard<std::mutex> lock(app.rgb.mutex);
  if (app.rgb.rgb.empty() || nowSec() - app.rgb.timeSec > 1.0)
    return {190, 190, 190};  // sem cor fresca: cinza honesto
  Vec3 local = scan::quatRotate(scan::quatConj(headQuat), world - headPos);
  if (local.z > -0.05f) return {190, 190, 190};
  float u, v;
  if (app.rgb.hasIntrinsics && app.rgb.srcW > 0) {
    float sx = (float)app.rgb.w / app.rgb.srcW;
    float sy = (float)app.rgb.h / app.rgb.srcH;
    u = (app.rgb.cx * sx + app.rgb.fx * sx * (local.x / -local.z)) / app.rgb.w;
    v = (app.rgb.cy * sy - app.rgb.fy * sy * (local.y / -local.z)) / app.rgb.h;
  } else {
    // Sem intrinsecos: assume ~90 graus de FOV horizontal/vertical.
    u = 0.5f + 0.5f * (local.x / -local.z);
    v = 0.5f - 0.5f * (local.y / -local.z);
  }
  if (u < 0 || u >= 1 || v < 0 || v >= 1) return {190, 190, 190};
  int ix = (int)(u * app.rgb.w), iy = (int)(v * app.rgb.h);
  size_t o = ((size_t)iy * app.rgb.w + ix) * 3;
  return {app.rgb.rgb[o], app.rgb.rgb[o + 1], app.rgb.rgb[o + 2]};
}

// ---- OpenXR -----------------------------------------------------------------
struct Swapchain {
  XrSwapchain handle = XR_NULL_HANDLE;
  int32_t width = 0, height = 0;
  std::vector<XrSwapchainImageOpenGLESKHR> images;
  GLuint depthRb = 0;
};

struct XrApp {
  App app;
  Camera camera;
  Renderer renderer;
  android_app* android = nullptr;

  XrInstance instance = XR_NULL_HANDLE;
  XrSystemId system = XR_NULL_SYSTEM_ID;
  XrSession session = XR_NULL_HANDLE;
  XrSpace refSpace = XR_NULL_HANDLE, viewSpace = XR_NULL_HANDLE;
  XrActionSet actionSet = XR_NULL_HANDLE;
  XrAction triggerAction = XR_NULL_HANDLE, squeezeAction = XR_NULL_HANDLE;
  XrAction primaryAction = XR_NULL_HANDLE, secondaryAction = XR_NULL_HANDLE;
  XrAction thumbClickAction = XR_NULL_HANDLE;
  XrPath handPaths[2] = {XR_NULL_PATH, XR_NULL_PATH};
  Swapchain swapchains[2];
  XrViewConfigurationView viewConfigs[2]{};
  EGLDisplay display = EGL_NO_DISPLAY;
  EGLConfig config = nullptr;
  EGLContext context = EGL_NO_CONTEXT;
  EGLSurface pbuffer = EGL_NO_SURFACE;
  GLuint framebuffer = 0;
  bool sessionRunning = false, focused = false, quit = false;
  XrTime lastTime = 0;
  bool prevTrigger[2] = {}, prevGrip[2] = {}, prevPrimary[2] = {};
  bool prevSecondary[2] = {}, prevThumb[2] = {};
  double lastCameraTry = 0, lastCapture = 0;
  XrPosef headPose{};  // ultima pose da cabeca (espaco local)
  bool headValid = false;

  // Passthrough
  XrPassthroughFB passthrough = XR_NULL_HANDLE;
  XrPassthroughLayerFB passthroughLayer = XR_NULL_HANDLE;
  PFN_xrCreatePassthroughFB createPassthrough = nullptr;
  PFN_xrDestroyPassthroughFB destroyPassthrough = nullptr;
  PFN_xrCreatePassthroughLayerFB createPassthroughLayer = nullptr;
  PFN_xrDestroyPassthroughLayerFB destroyPassthroughLayer = nullptr;

  // Profundidade do ambiente
  bool hasDepthExt = false;
  XrEnvironmentDepthProviderMETA depthProvider = XR_NULL_HANDLE;
  XrEnvironmentDepthSwapchainMETA depthSwapchain = XR_NULL_HANDLE;
  std::vector<XrSwapchainImageOpenGLESKHR> depthImages;
  uint32_t depthW = 0, depthH = 0;
  PFN_createDepthProvider createDepthProvider = nullptr;
  PFN_destroyDepthProvider destroyDepthProvider = nullptr;
  PFN_startStopDepthProvider startDepthProvider = nullptr;
  PFN_startStopDepthProvider stopDepthProvider = nullptr;
  PFN_createDepthSwapchain createDepthSwapchain = nullptr;
  PFN_destroyDepthSwapchain destroyDepthSwapchain = nullptr;
  PFN_enumDepthImages enumDepthImages = nullptr;
  PFN_depthSwapchainState depthSwapchainState = nullptr;
  PFN_acquireDepthImage acquireDepthImage = nullptr;
  // Leitura GPU->CPU da textura de profundidade
  GLuint depthFbo = 0, depthColorTex = 0;
  GLuint depthProgArray = 0, depthProg2d = 0;
  int depthTarget = 0;  // 0 desconhecido, 1 array, 2 textura 2D
  static constexpr int kDepthRead = 160;  // leitura reduzida 160x160/olho

  bool initEgl() {
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr))
      return false;
    const EGLint configAttribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24, EGL_NONE};
    EGLint num = 0;
    if (!eglChooseConfig(display, configAttribs, &config, 1, &num) || num == 0)
      return false;
    const EGLint ctxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctxAttribs);
    if (context == EGL_NO_CONTEXT) return false;
    if (!eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context)) {
      const EGLint pbAttribs[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
      pbuffer = eglCreatePbufferSurface(display, config, pbAttribs);
      if (pbuffer == EGL_NO_SURFACE ||
          !eglMakeCurrent(display, pbuffer, pbuffer, context))
        return false;
    }
    LOGI("EGL ok: %s", glGetString(GL_VERSION));
    return true;
  }

  bool init(android_app* androidApp) {
    android = androidApp;
    camera.app = &app;
    PFN_xrInitializeLoaderKHR initLoader = nullptr;
    xrGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR",
                          (PFN_xrVoidFunction*)&initLoader);
    if (initLoader) {
      XrLoaderInitInfoAndroidKHR info{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR, nullptr,
                                      androidApp->activity->vm,
                                      androidApp->activity->clazz};
      xrOk(initLoader((const XrLoaderInitInfoBaseHeaderKHR*)&info),
           "xrInitializeLoaderKHR");
    }
    uint32_t extCount = 0;
    xrEnumerateInstanceExtensionProperties(nullptr, 0, &extCount, nullptr);
    std::vector<XrExtensionProperties> exts(extCount, {XR_TYPE_EXTENSION_PROPERTIES});
    xrEnumerateInstanceExtensionProperties(nullptr, extCount, &extCount, exts.data());
    bool hasGles = false, hasLocalFloor = false, hasPassthrough = false;
    for (auto& e : exts) {
      LOGI("Extensao: %s", e.extensionName);
      if (!std::strcmp(e.extensionName, XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME)) hasGles = true;
      if (!std::strcmp(e.extensionName, XR_EXT_LOCAL_FLOOR_EXTENSION_NAME)) hasLocalFloor = true;
      if (!std::strcmp(e.extensionName, XR_FB_PASSTHROUGH_EXTENSION_NAME)) hasPassthrough = true;
      if (!std::strcmp(e.extensionName, "XR_META_environment_depth")) hasDepthExt = true;
      if (!std::strcmp(e.extensionName, "XR_FB_scene")) app.sceneExt = true;
    }
    app.depthExt = hasDepthExt;
    if (!hasGles) { LOGE("XR_KHR_opengl_es_enable ausente"); return false; }
    std::vector<const char*> enabled = {XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME};
    if (hasLocalFloor) enabled.push_back(XR_EXT_LOCAL_FLOOR_EXTENSION_NAME);
    if (hasPassthrough) enabled.push_back(XR_FB_PASSTHROUGH_EXTENSION_NAME);
    if (hasDepthExt) enabled.push_back("XR_META_environment_depth");

    XrInstanceCreateInfo ici{XR_TYPE_INSTANCE_CREATE_INFO};
    std::strncpy(ici.applicationInfo.applicationName, "RoomScaner VR",
                 XR_MAX_APPLICATION_NAME_SIZE - 1);
    ici.applicationInfo.applicationVersion = 1;
    std::strncpy(ici.applicationInfo.engineName, "OpenXR nativo",
                 XR_MAX_ENGINE_NAME_SIZE - 1);
    ici.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 0);
    ici.enabledExtensionCount = (uint32_t)enabled.size();
    ici.enabledExtensionNames = enabled.data();
    if (!xrOk(xrCreateInstance(&ici, &instance), "xrCreateInstance")) return false;

    XrSystemGetInfo sgi{XR_TYPE_SYSTEM_GET_INFO};
    sgi.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
    if (!xrOk(xrGetSystem(instance, &sgi, &system), "xrGetSystem")) return false;

    PFN_xrGetOpenGLESGraphicsRequirementsKHR getReq = nullptr;
    xrGetInstanceProcAddr(instance, "xrGetOpenGLESGraphicsRequirementsKHR",
                          (PFN_xrVoidFunction*)&getReq);
    if (getReq) {
      XrGraphicsRequirementsOpenGLESKHR req{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
      xrOk(getReq(instance, system, &req), "xrGetOpenGLESGraphicsRequirementsKHR");
    }
    if (!initEgl()) { LOGE("EGL falhou"); return false; }
    if (!renderer.init()) { LOGE("Renderer falhou"); return false; }

    XrGraphicsBindingOpenGLESAndroidKHR binding{
        XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR, nullptr, display, config,
        context};
    XrSessionCreateInfo sci{XR_TYPE_SESSION_CREATE_INFO};
    sci.next = &binding;
    sci.systemId = system;
    if (!xrOk(xrCreateSession(instance, &sci, &session), "xrCreateSession"))
      return false;

    uint32_t spaceCount = 0;
    xrEnumerateReferenceSpaces(session, 0, &spaceCount, nullptr);
    std::vector<XrReferenceSpaceType> spaces(spaceCount);
    xrEnumerateReferenceSpaces(session, spaceCount, &spaceCount, spaces.data());
    auto hasSpace = [&](XrReferenceSpaceType t) {
      for (auto s : spaces) if (s == t) return true;
      return false;
    };
    XrReferenceSpaceType chosen = XR_REFERENCE_SPACE_TYPE_LOCAL;
    if (hasSpace(XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR))
      chosen = XR_REFERENCE_SPACE_TYPE_LOCAL_FLOOR;
    else if (hasSpace(XR_REFERENCE_SPACE_TYPE_STAGE))
      chosen = XR_REFERENCE_SPACE_TYPE_STAGE;
    XrReferenceSpaceCreateInfo rsci{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
    rsci.referenceSpaceType = chosen;
    rsci.poseInReferenceSpace.orientation.w = 1.0f;
    if (!xrOk(xrCreateReferenceSpace(session, &rsci, &refSpace),
              "xrCreateReferenceSpace"))
      return false;
    rsci.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
    xrCreateReferenceSpace(session, &rsci, &viewSpace);
    LOGI("Reference space %d", (int)chosen);

    if (!createActions()) return false;
    if (!createSwapchains()) return false;
    if (hasPassthrough) initPassthrough();
    if (hasDepthExt) initDepth();
    glGenFramebuffers(1, &framebuffer);

    // Permissoes + pasta de exportacao + camera (tenta ja; repete no loop
    // ate a permissao ser concedida).
    requestPermissions(androidApp);
    std::string ext = externalFilesDir(androidApp);
    if (!ext.empty()) {
      app.exportDir = ext + "/scans";
      mkdir(app.exportDir.c_str(), 0775);
    }
    LOGI("Pasta de exportacao: %s", app.exportDir.c_str());
    return true;
  }

  void initPassthrough() {
    XrSystemPassthroughPropertiesFB props{XR_TYPE_SYSTEM_PASSTHROUGH_PROPERTIES_FB};
    XrSystemProperties sysProps{XR_TYPE_SYSTEM_PROPERTIES};
    sysProps.next = &props;
    if (!XR_SUCCEEDED(xrGetSystemProperties(instance, system, &sysProps)) ||
        !props.supportsPassthrough) {
      LOGI("Passthrough nao suportado neste headset");
      return;
    }
    xrGetInstanceProcAddr(instance, "xrCreatePassthroughFB",
                          (PFN_xrVoidFunction*)&createPassthrough);
    xrGetInstanceProcAddr(instance, "xrDestroyPassthroughFB",
                          (PFN_xrVoidFunction*)&destroyPassthrough);
    xrGetInstanceProcAddr(instance, "xrCreatePassthroughLayerFB",
                          (PFN_xrVoidFunction*)&createPassthroughLayer);
    xrGetInstanceProcAddr(instance, "xrDestroyPassthroughLayerFB",
                          (PFN_xrVoidFunction*)&destroyPassthroughLayer);
    if (!createPassthrough || !createPassthroughLayer) return;
    XrPassthroughCreateInfoFB ci{XR_TYPE_PASSTHROUGH_CREATE_INFO_FB};
    ci.flags = XR_PASSTHROUGH_IS_RUNNING_AT_CREATION_BIT_FB;
    if (!xrOk(createPassthrough(session, &ci, &passthrough), "xrCreatePassthroughFB"))
      return;
    XrPassthroughLayerCreateInfoFB li{XR_TYPE_PASSTHROUGH_LAYER_CREATE_INFO_FB};
    li.passthrough = passthrough;
    li.purpose = XR_PASSTHROUGH_LAYER_PURPOSE_RECONSTRUCTION_FB;
    if (!xrOk(createPassthroughLayer(session, &li, &passthroughLayer),
              "xrCreatePassthroughLayerFB"))
      return;
    app.passthroughOk = true;
    LOGI("Passthrough ligado");
  }

  GLuint makeDepthProgram(bool arrayTex) {
    const char* vs =
        "#version 300 es\nlayout(location=0) in vec2 aPos; out vec2 vUv;\n"
        "void main(){ vUv=aPos*0.5+0.5; gl_Position=vec4(aPos,0.0,1.0); }\n";
    // Empacota a profundidade nao-linear [0,1] em 16 bits (R,G) p/ leitura.
    std::string fs =
        "#version 300 es\nprecision highp float;\n"
        "uniform " + std::string(arrayTex ? "sampler2DArray" : "sampler2D") +
        " uDepth; uniform float uLayer; in vec2 vUv; out vec4 o;\n"
        "void main(){ float d = texture(uDepth, " +
        std::string(arrayTex ? "vec3(vUv, uLayer)" : "vUv") +
        ").r;\n"
        " float v = clamp(d, 0.0, 1.0) * 65535.0;\n"
        " o = vec4(floor(v/256.0)/255.0, mod(v,256.0)/255.0, 0.0, 1.0); }\n";
    auto compile = [](GLenum type, const char* src) {
      GLuint s = glCreateShader(type);
      glShaderSource(s, 1, &src, nullptr);
      glCompileShader(s);
      GLint ok = 0; glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
      if (!ok) {
        char log[512]; glGetShaderInfoLog(s, sizeof(log), nullptr, log);
        LOGE("Depth shader: %s", log);
      }
      return s;
    };
    GLuint prog = glCreateProgram();
    glAttachShader(prog, compile(GL_VERTEX_SHADER, vs));
    glAttachShader(prog, compile(GL_FRAGMENT_SHADER, fs.c_str()));
    glLinkProgram(prog);
    GLint ok = 0; glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) { LOGE("Depth program link falhou"); return 0; }
    return prog;
  }

  void initDepth() {
    DepthSystemProps props{kTypeDepthSystemProps, nullptr, XR_FALSE};
    XrSystemProperties sysProps{XR_TYPE_SYSTEM_PROPERTIES};
    sysProps.next = &props;
    if (XR_SUCCEEDED(xrGetSystemProperties(instance, system, &sysProps)))
      LOGI("supportsEnvironmentDepth=%d", (int)props.supportsEnvironmentDepth);
    auto load = [&](const char* name, void** fn) {
      xrGetInstanceProcAddr(instance, name, (PFN_xrVoidFunction*)fn);
    };
    load("xrCreateEnvironmentDepthProviderMETA", (void**)&createDepthProvider);
    load("xrDestroyEnvironmentDepthProviderMETA", (void**)&destroyDepthProvider);
    load("xrStartEnvironmentDepthProviderMETA", (void**)&startDepthProvider);
    load("xrStopEnvironmentDepthProviderMETA", (void**)&stopDepthProvider);
    load("xrCreateEnvironmentDepthSwapchainMETA", (void**)&createDepthSwapchain);
    load("xrDestroyEnvironmentDepthSwapchainMETA", (void**)&destroyDepthSwapchain);
    load("xrEnumerateEnvironmentDepthSwapchainImagesMETA", (void**)&enumDepthImages);
    load("xrGetEnvironmentDepthSwapchainStateMETA", (void**)&depthSwapchainState);
    load("xrAcquireEnvironmentDepthImageMETA", (void**)&acquireDepthImage);
    if (!createDepthProvider || !createDepthSwapchain || !acquireDepthImage) {
      LOGE("Funcoes de profundidade ausentes");
      return;
    }
    DepthProviderCreateInfo pci{kTypeDepthProviderCreate, nullptr, 0};
    if (!xrOk(createDepthProvider(session, &pci, &depthProvider),
              "xrCreateEnvironmentDepthProviderMETA"))
      return;
    DepthSwapchainCreateInfo sci{kTypeDepthSwapchainCreate, nullptr, 0};
    if (!xrOk(createDepthSwapchain(depthProvider, &sci, &depthSwapchain),
              "xrCreateEnvironmentDepthSwapchainMETA"))
      return;
    if (depthSwapchainState) {
      DepthSwapchainState state{kTypeDepthSwapchainState, nullptr, 0, 0};
      if (XR_SUCCEEDED(depthSwapchainState(depthSwapchain, &state))) {
        depthW = state.width; depthH = state.height;
      }
    }
    uint32_t imgCount = 0;
    if (enumDepthImages) {
      enumDepthImages(depthSwapchain, 0, &imgCount, nullptr);
      depthImages.assign(imgCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
      enumDepthImages(depthSwapchain, imgCount, &imgCount,
                      (XrSwapchainImageBaseHeader*)depthImages.data());
    }
    LOGI("Profundidade: swapchain %ux%u, %u imagens", depthW, depthH, imgCount);
    if (startDepthProvider)
      xrOk(startDepthProvider(depthProvider), "xrStartEnvironmentDepthProviderMETA");
    // FBO de leitura reduzida
    glGenFramebuffers(1, &depthFbo);
    glGenTextures(1, &depthColorTex);
    glBindTexture(GL_TEXTURE_2D, depthColorTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, kDepthRead, kDepthRead, 0, GL_RGBA,
                 GL_UNSIGNED_BYTE, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    depthProgArray = makeDepthProgram(true);
    depthProg2d = makeDepthProgram(false);
    app.depthOk = !depthImages.empty();
  }

  // Le a textura de profundidade (olho `eye`) reduzida e funde nos voxels.
  // Chamado entre xrBeginFrame e xrEndFrame (exigencia da extensao).
  void captureDepth(XrTime displayTime) {
    if (!app.depthOk || !acquireDepthImage) return;
    DepthImageAcquireInfo info{kTypeDepthImageAcquire, nullptr, refSpace,
                               displayTime};
    DepthImage image{};
    image.type = kTypeDepthImage;
    image.views[0].type = kTypeDepthImageView;
    image.views[1].type = kTypeDepthImageView;
    XrResult r = acquireDepthImage(depthProvider, &info, &image);
    if (!XR_SUCCEEDED(r)) {
      if (app.depthFrames == 0)
        LOGI("Profundidade ainda indisponivel (%d)", (int)r);
      return;
    }
    if (image.swapchainIndex >= depthImages.size()) return;
    GLuint tex = depthImages[image.swapchainIndex].image;
    app.depthFrames++;

    // Descobre se a textura e array (2 camadas) ou 2D, uma unica vez.
    if (depthTarget == 0) {
      GLuint testFbo = 0;
      glGenFramebuffers(1, &testFbo);
      glBindFramebuffer(GL_FRAMEBUFFER, testFbo);
      glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, tex, 0, 0);
      depthTarget =
          glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE
              ? 1 : 2;
      glBindFramebuffer(GL_FRAMEBUFFER, 0);
      glDeleteFramebuffers(1, &testFbo);
      LOGI("Textura de profundidade: %s",
           depthTarget == 1 ? "TEXTURE_2D_ARRAY" : "TEXTURE_2D");
    }
    GLenum target = depthTarget == 1 ? GL_TEXTURE_2D_ARRAY : GL_TEXTURE_2D;
    glBindTexture(target, tex);
    glTexParameteri(target, GL_TEXTURE_COMPARE_MODE, GL_NONE);
    glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_NEAREST);

    Vec3 headPos{headPose.position.x, headPose.position.y, headPose.position.z};
    Quat headQuat = toQuat(headPose.orientation);
    std::vector<uint8_t> pixels((size_t)kDepthRead * kDepthRead * 4);
    float quad[] = {-1, -1, 1, -1, -1, 1, 1, 1};
    GLuint quadVbo = 0;
    glGenBuffers(1, &quadVbo);

    for (int eye = 0; eye < 2; eye++) {
      glBindFramebuffer(GL_FRAMEBUFFER, depthFbo);
      glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D,
                             depthColorTex, 0);
      glViewport(0, 0, kDepthRead, kDepthRead);
      glDisable(GL_DEPTH_TEST);
      GLuint prog = depthTarget == 1 ? depthProgArray : depthProg2d;
      if (!prog) continue;
      glUseProgram(prog);
      glActiveTexture(GL_TEXTURE0);
      glBindTexture(target, tex);
      glUniform1i(glGetUniformLocation(prog, "uDepth"), 0);
      glUniform1f(glGetUniformLocation(prog, "uLayer"), (float)eye);
      glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
      glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STREAM_DRAW);
      glEnableVertexAttribArray(0);
      glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 8, (void*)0);
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
      glDisableVertexAttribArray(0);
      glReadPixels(0, 0, kDepthRead, kDepthRead, GL_RGBA, GL_UNSIGNED_BYTE,
                   pixels.data());
      glBindFramebuffer(GL_FRAMEBUFFER, 0);

      const DepthImageView& view = image.views[eye];
      Vec3 viewPos{view.pose.position.x, view.pose.position.y,
                   view.pose.position.z};
      Quat viewQuat = toQuat(view.pose.orientation);
      // Amostra 1 a cada 2 pixels da leitura (80x80 por olho por captura).
      for (int y = 0; y < kDepthRead; y += 2) {
        for (int x = 0; x < kDepthRead; x += 2) {
          size_t o = ((size_t)y * kDepthRead + x) * 4;
          float d = (pixels[o] * 256.0f + pixels[o + 1]) / 65535.0f;
          float z = scan::linearizeDepth(d, image.nearZ, image.farZ);
          if (z < 0.15f || z > 6.0f) continue;
          float u = (x + 0.5f) / kDepthRead;
          float v = 1.0f - (y + 0.5f) / kDepthRead;  // GL: origem embaixo
          Vec3 local;
          if (!scan::unproject(u, v, z, view.fov.angleLeft, view.fov.angleRight,
                               view.fov.angleUp, view.fov.angleDown, local))
            continue;
          Vec3 world = viewPos + scan::quatRotate(viewQuat, local);
          Color c = sampleColor(app, world, headPos, headQuat);
          if (app.grid.add(world, c)) app.pointsAdded++;
        }
      }
    }
    glDeleteBuffers(1, &quadVbo);
    glEnable(GL_DEPTH_TEST);
  }

  bool createActions() {
    XrActionSetCreateInfo asci{XR_TYPE_ACTION_SET_CREATE_INFO};
    std::strncpy(asci.actionSetName, "scanner", XR_MAX_ACTION_SET_NAME_SIZE - 1);
    std::strncpy(asci.localizedActionSetName, "Scanner",
                 XR_MAX_LOCALIZED_ACTION_SET_NAME_SIZE - 1);
    if (!xrOk(xrCreateActionSet(instance, &asci, &actionSet), "xrCreateActionSet"))
      return false;
    xrStringToPath(instance, "/user/hand/left", &handPaths[0]);
    xrStringToPath(instance, "/user/hand/right", &handPaths[1]);
    auto makeAction = [&](const char* name, XrActionType type, XrAction& out) {
      XrActionCreateInfo aci{XR_TYPE_ACTION_CREATE_INFO};
      std::strncpy(aci.actionName, name, XR_MAX_ACTION_NAME_SIZE - 1);
      std::strncpy(aci.localizedActionName, name,
                   XR_MAX_LOCALIZED_ACTION_NAME_SIZE - 1);
      aci.actionType = type;
      aci.countSubactionPaths = 2;
      aci.subactionPaths = handPaths;
      return xrOk(xrCreateAction(actionSet, &aci, &out), "xrCreateAction");
    };
    if (!makeAction("trigger", XR_ACTION_TYPE_FLOAT_INPUT, triggerAction)) return false;
    if (!makeAction("squeeze", XR_ACTION_TYPE_FLOAT_INPUT, squeezeAction)) return false;
    if (!makeAction("primary", XR_ACTION_TYPE_BOOLEAN_INPUT, primaryAction)) return false;
    if (!makeAction("secondary", XR_ACTION_TYPE_BOOLEAN_INPUT, secondaryAction)) return false;
    if (!makeAction("thumbclick", XR_ACTION_TYPE_BOOLEAN_INPUT, thumbClickAction)) return false;
    XrPath profile;
    xrStringToPath(instance, "/interaction_profiles/oculus/touch_controller", &profile);
    std::vector<XrActionSuggestedBinding> bindings;
    auto bind = [&](XrAction action, const char* path) {
      XrPath p;
      xrStringToPath(instance, path, &p);
      bindings.push_back({action, p});
    };
    bind(triggerAction, "/user/hand/left/input/trigger/value");
    bind(triggerAction, "/user/hand/right/input/trigger/value");
    bind(squeezeAction, "/user/hand/left/input/squeeze/value");
    bind(squeezeAction, "/user/hand/right/input/squeeze/value");
    bind(primaryAction, "/user/hand/left/input/x/click");
    bind(primaryAction, "/user/hand/right/input/a/click");
    bind(secondaryAction, "/user/hand/left/input/y/click");
    bind(secondaryAction, "/user/hand/right/input/b/click");
    bind(thumbClickAction, "/user/hand/left/input/thumbstick/click");
    bind(thumbClickAction, "/user/hand/right/input/thumbstick/click");
    XrInteractionProfileSuggestedBinding sugg{
        XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING, nullptr, profile,
        (uint32_t)bindings.size(), bindings.data()};
    xrOk(xrSuggestInteractionProfileBindings(instance, &sugg), "xrSuggestBindings");
    XrSessionActionSetsAttachInfo attach{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
    attach.countActionSets = 1;
    attach.actionSets = &actionSet;
    return xrOk(xrAttachSessionActionSets(session, &attach),
                "xrAttachSessionActionSets");
  }

  bool createSwapchains() {
    uint32_t viewCount = 0;
    xrEnumerateViewConfigurationViews(instance, system,
                                      XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 0,
                                      &viewCount, nullptr);
    if (viewCount != 2) { LOGE("viewCount=%u", viewCount); return false; }
    for (auto& vc : viewConfigs) vc.type = XR_TYPE_VIEW_CONFIGURATION_VIEW;
    xrEnumerateViewConfigurationViews(instance, system,
                                      XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, 2,
                                      &viewCount, viewConfigs);
    uint32_t fmtCount = 0;
    xrEnumerateSwapchainFormats(session, 0, &fmtCount, nullptr);
    std::vector<int64_t> formats(fmtCount);
    xrEnumerateSwapchainFormats(session, fmtCount, &fmtCount, formats.data());
    int64_t chosen = formats.empty() ? GL_RGBA8 : formats[0];
    for (int64_t want : {(int64_t)GL_SRGB8_ALPHA8, (int64_t)GL_RGBA8}) {
      bool found = false;
      for (int64_t f : formats) if (f == want) found = true;
      if (found) { chosen = want; break; }
    }
    for (int eye = 0; eye < 2; eye++) {
      Swapchain& sc = swapchains[eye];
      sc.width = (int32_t)viewConfigs[eye].recommendedImageRectWidth;
      sc.height = (int32_t)viewConfigs[eye].recommendedImageRectHeight;
      XrSwapchainCreateInfo sci{XR_TYPE_SWAPCHAIN_CREATE_INFO};
      sci.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT;
      sci.format = chosen;
      sci.sampleCount = 1;
      sci.width = sc.width;
      sci.height = sc.height;
      sci.faceCount = 1;
      sci.arraySize = 1;
      sci.mipCount = 1;
      if (!xrOk(xrCreateSwapchain(session, &sci, &sc.handle), "xrCreateSwapchain"))
        return false;
      uint32_t imgCount = 0;
      xrEnumerateSwapchainImages(sc.handle, 0, &imgCount, nullptr);
      sc.images.assign(imgCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
      xrEnumerateSwapchainImages(sc.handle, imgCount, &imgCount,
                                 (XrSwapchainImageBaseHeader*)sc.images.data());
      glGenRenderbuffers(1, &sc.depthRb);
      glBindRenderbuffer(GL_RENDERBUFFER, sc.depthRb);
      glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, sc.width,
                            sc.height);
    }
    return true;
  }

  void pollEvents() {
    XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
    while (xrPollEvent(instance, &event) == XR_SUCCESS) {
      if (event.type == XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED) {
        auto* e = (XrEventDataSessionStateChanged*)&event;
        LOGI("Session state %d", (int)e->state);
        switch (e->state) {
          case XR_SESSION_STATE_READY: {
            XrSessionBeginInfo begin{XR_TYPE_SESSION_BEGIN_INFO};
            begin.primaryViewConfigurationType =
                XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
            if (xrOk(xrBeginSession(session, &begin), "xrBeginSession"))
              sessionRunning = true;
            break;
          }
          case XR_SESSION_STATE_STOPPING:
            xrEndSession(session);
            sessionRunning = false;
            break;
          case XR_SESSION_STATE_EXITING:
          case XR_SESSION_STATE_LOSS_PENDING:
            quit = true;
            break;
          case XR_SESSION_STATE_FOCUSED:
            focused = true;
            break;
          case XR_SESSION_STATE_VISIBLE:
          case XR_SESSION_STATE_SYNCHRONIZED:
            focused = false;
            break;
          default:
            break;
        }
      }
      event = {XR_TYPE_EVENT_DATA_BUFFER};
    }
  }

  void readHands(HandInput hands[2]) {
    if (focused) {
      XrActiveActionSet active{actionSet, XR_NULL_PATH};
      XrActionsSyncInfo sync{XR_TYPE_ACTIONS_SYNC_INFO};
      sync.countActiveActionSets = 1;
      sync.activeActionSets = &active;
      xrSyncActions(session, &sync);
    }
    for (int h = 0; h < 2; h++) {
      auto floatState = [&](XrAction action) {
        XrActionStateGetInfo info{XR_TYPE_ACTION_STATE_GET_INFO};
        info.action = action;
        info.subactionPath = handPaths[h];
        XrActionStateFloat state{XR_TYPE_ACTION_STATE_FLOAT};
        if (XR_SUCCEEDED(xrGetActionStateFloat(session, &info, &state)) &&
            state.isActive)
          return state.currentState;
        return 0.0f;
      };
      auto boolState = [&](XrAction action) {
        XrActionStateGetInfo info{XR_TYPE_ACTION_STATE_GET_INFO};
        info.action = action;
        info.subactionPath = handPaths[h];
        XrActionStateBoolean state{XR_TYPE_ACTION_STATE_BOOLEAN};
        return XR_SUCCEEDED(xrGetActionStateBoolean(session, &info, &state)) &&
               state.isActive && state.currentState;
      };
      bool trig = floatState(triggerAction) > 0.55f;
      hands[h].triggerPressed = trig && !prevTrigger[h];
      prevTrigger[h] = trig;
      bool grip = floatState(squeezeAction) > 0.55f;
      hands[h].gripPressed = grip && !prevGrip[h];
      prevGrip[h] = grip;
      bool prim = boolState(primaryAction);
      hands[h].primaryPressed = prim && !prevPrimary[h];
      prevPrimary[h] = prim;
      bool sec = boolState(secondaryAction);
      hands[h].secondaryPressed = sec && !prevSecondary[h];
      prevSecondary[h] = sec;
      bool thumb = boolState(thumbClickAction);
      hands[h].thumbPressed = thumb && !prevThumb[h];
      prevThumb[h] = thumb;
    }
  }

  void handleInput(const HandInput hands[2]) {
    static const float kVoxels[3] = {0.02f, 0.03f, 0.05f};
    for (int h = 0; h < 2; h++) {
      if (hands[h].triggerPressed) {
        app.capturing = !app.capturing;
        app.status = app.capturing ? "CAPTURANDO - OLHE DEVAGAR"
                                   : "PAUSADO";
        LOGI("Captura %s", app.capturing ? "ligada" : "pausada");
      }
      if (hands[h].primaryPressed) exportScan(app);
      if (hands[h].gripPressed) {
        app.grid.clear();
        app.pointsAdded = 0;
        app.status = "LIMPO - GATILHO PARA CAPTURAR";
      }
      if (hands[h].secondaryPressed) {
        app.voxelIdx = (app.voxelIdx + 1) % 3;
        app.grid.setVoxelSize(kVoxels[app.voxelIdx]);
        char buf[64];
        std::snprintf(buf, sizeof(buf), "VOXEL %d CM (LIMPO)",
                      (int)(kVoxels[app.voxelIdx] * 100));
        app.status = buf;
      }
      if (hands[h].thumbPressed) app.showPoints = !app.showPoints;
    }
  }

  std::vector<std::string> hudLines() {
    std::vector<std::string> lines;
    lines.push_back("ROOMSCANER VR");
    lines.push_back(app.status);
    char buf[128];
    std::snprintf(buf, sizeof(buf), "PONTOS %zu  VOXEL %d CM",
                  app.grid.size(), (int)(app.grid.voxelSize() * 100));
    lines.push_back(buf);
    lines.push_back(app.passthroughOk ? "PASSTHROUGH OK"
                                      : "PASSTHROUGH INDISPONIVEL");
    if (app.depthOk)
      std::snprintf(buf, sizeof(buf), "PROFUNDIDADE OK (%ld QUADROS)",
                    app.depthFrames);
    else if (app.depthExt)
      std::snprintf(buf, sizeof(buf), "PROFUNDIDADE: AGUARDANDO");
    else
      std::snprintf(buf, sizeof(buf), "SEM PROFUNDIDADE: MODO SO RGB");
    lines.push_back(buf);
    lines.push_back(app.cameraStatus);
    if (!app.depthExt && app.sceneExt)
      lines.push_back("CENA FB PRESENTE, NAO USADA NESTA VERSAO");
    if (nowSec() < app.exportMsgUntil) lines.push_back(app.exportMsg);
    lines.push_back("GATILHO CAPTURA - A/X EXPORTA");
    lines.push_back("GRIP LIMPA - B/Y VOXEL");
    return lines;
  }

  void drawScene(const Mat4& vp) {
    // Nuvem previa sobre o passthrough
    if (app.showPoints && app.grid.size() > 0) {
      double t = nowSec();
      if (app.previewCount != app.grid.size() && t - app.previewAt > 0.5) {
        app.preview = app.grid.points();
        app.previewCount = app.grid.size();
        app.previewAt = t;
      }
      std::vector<float> verts;
      verts.reserve(app.preview.size() * 6);
      for (auto& p : app.preview) pushVert(verts, p.pos, p.color);
      glEnable(GL_DEPTH_TEST);
      renderer.draw(verts, GL_POINTS, vp, 6.0f);
    }
    // HUD preso a cabeca (painel a 1,4 m, abaixo do centro)
    if (!headValid) return;
    Vec3 headPos{headPose.position.x, headPose.position.y, headPose.position.z};
    Quat q = toQuat(headPose.orientation);
    Vec3 right = scan::quatRotate(q, {1, 0, 0});
    Vec3 up = scan::quatRotate(q, {0, 1, 0});
    Vec3 fwd = scan::quatRotate(q, {0, 0, -1});
    auto lines = hudLines();
    float charH = 0.028f, lineH = 0.042f;
    float panelW = 0;
    for (auto& l : lines) panelW = std::max(panelW, textWidth(l, charH));
    panelW += 0.06f;
    float panelH = lineH * lines.size() + 0.05f;
    Vec3 center = headPos + fwd * 1.4f + up * -0.32f;
    Vec3 origin = center - right * (panelW / 2) - up * (panelH / 2);
    std::vector<float> panel;
    pushQuad(panel, origin, origin + right * panelW,
             origin + right * panelW + up * panelH, origin + up * panelH,
             {12, 18, 28});
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDisable(GL_DEPTH_TEST);
    renderer.draw(panel, GL_TRIANGLES, vp);
    glDisable(GL_BLEND);
    std::vector<float> text;
    for (size_t i = 0; i < lines.size(); i++) {
      Vec3 lineOrigin = origin + right * 0.03f +
                        up * (panelH - 0.04f - charH - i * lineH);
      Color c = i == 0 ? Color{120, 220, 255}
                       : (app.capturing && i == 1 ? Color{120, 255, 140}
                                                  : Color{235, 240, 245});
      pushText(text, lines[i], lineOrigin, right, up, charH, c);
    }
    renderer.draw(text, GL_TRIANGLES, vp);
    glEnable(GL_DEPTH_TEST);
  }

  void renderFrame() {
    XrFrameWaitInfo waitInfo{XR_TYPE_FRAME_WAIT_INFO};
    XrFrameState frameState{XR_TYPE_FRAME_STATE};
    if (!xrOk(xrWaitFrame(session, &waitInfo, &frameState), "xrWaitFrame")) return;
    XrFrameBeginInfo beginInfo{XR_TYPE_FRAME_BEGIN_INFO};
    xrBeginFrame(session, &beginInfo);
    lastTime = frameState.predictedDisplayTime;

    HandInput hands[2];
    readHands(hands);
    handleInput(hands);

    // Pose da cabeca p/ HUD e alinhamento de cor
    if (viewSpace != XR_NULL_HANDLE) {
      XrSpaceLocation loc{XR_TYPE_SPACE_LOCATION};
      if (XR_SUCCEEDED(xrLocateSpace(viewSpace, refSpace,
                                     frameState.predictedDisplayTime, &loc)) &&
          (loc.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT)) {
        headPose = loc.pose;
        headValid = true;
      }
    }

    // Camera: tenta abrir ate conseguir (permissao pode chegar depois).
    double t = nowSec();
    if (!camera.running && t - lastCameraTry > 2.0) {
      lastCameraTry = t;
      if (permissionGranted(android, "horizonos.permission.HEADSET_CAMERA") ||
          permissionGranted(android, "android.permission.CAMERA"))
        camera.start();
    }

    // Captura de profundidade a ~8 Hz enquanto capturando.
    if (app.capturing && t - lastCapture > 0.12) {
      lastCapture = t;
      captureDepth(frameState.predictedDisplayTime);
    }

    XrCompositionLayerProjection layer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
    XrCompositionLayerProjectionView layerViews[2]{};
    XrCompositionLayerPassthroughFB ptLayer{XR_TYPE_COMPOSITION_LAYER_PASSTHROUGH_FB};
    ptLayer.space = refSpace;
    ptLayer.layerHandle = passthroughLayer;
    bool usePassthrough = app.passthroughOk;
    const XrCompositionLayerBaseHeader* layers[2] = {
        (const XrCompositionLayerBaseHeader*)&ptLayer,
        (const XrCompositionLayerBaseHeader*)&layer};
    bool haveLayer = false;

    if (frameState.shouldRender) {
      XrViewLocateInfo locateInfo{XR_TYPE_VIEW_LOCATE_INFO};
      locateInfo.viewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
      locateInfo.displayTime = frameState.predictedDisplayTime;
      locateInfo.space = refSpace;
      XrViewState viewState{XR_TYPE_VIEW_STATE};
      uint32_t viewCount = 0;
      XrView views[2]{{XR_TYPE_VIEW}, {XR_TYPE_VIEW}};
      if (XR_SUCCEEDED(xrLocateViews(session, &locateInfo, &viewState, 2,
                                     &viewCount, views)) &&
          viewCount == 2) {
        haveLayer = true;
        layer.space = refSpace;
        layer.viewCount = 2;
        layer.views = layerViews;
        for (int eye = 0; eye < 2; eye++) {
          Swapchain& sc = swapchains[eye];
          uint32_t imgIndex = 0;
          XrSwapchainImageAcquireInfo acq{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
          xrAcquireSwapchainImage(sc.handle, &acq, &imgIndex);
          XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
          wait.timeout = XR_INFINITE_DURATION;
          xrWaitSwapchainImage(sc.handle, &wait);
          glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
          glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                                 GL_TEXTURE_2D, sc.images[imgIndex].image, 0);
          glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT,
                                    GL_RENDERBUFFER, sc.depthRb);
          glViewport(0, 0, sc.width, sc.height);
          if (usePassthrough) glClearColor(0, 0, 0, 0);
          else glClearColor(0.05f, 0.06f, 0.09f, 1.0f);
          glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
          Mat4 vp = matMul(projectionFromFov(views[eye].fov, 0.05f, 50.0f),
                           viewFromPose(views[eye].pose));
          drawScene(vp);
          glBindFramebuffer(GL_FRAMEBUFFER, 0);
          XrSwapchainImageReleaseInfo rel{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
          xrReleaseSwapchainImage(sc.handle, &rel);
          layerViews[eye].type = XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW;
          layerViews[eye].pose = views[eye].pose;
          layerViews[eye].fov = views[eye].fov;
          layerViews[eye].subImage.swapchain = sc.handle;
          layerViews[eye].subImage.imageRect.offset = {0, 0};
          layerViews[eye].subImage.imageRect.extent = {sc.width, sc.height};
        }
      }
    }
    XrFrameEndInfo endInfo{XR_TYPE_FRAME_END_INFO};
    endInfo.displayTime = frameState.predictedDisplayTime;
    endInfo.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
    endInfo.layerCount = haveLayer ? (usePassthrough ? 2 : 1) : 0;
    endInfo.layers = haveLayer ? (usePassthrough ? layers : &layers[1]) : nullptr;
    xrEndFrame(session, &endInfo);
  }

  void shutdown() {
    camera.stop();
    if (depthProvider && stopDepthProvider) stopDepthProvider(depthProvider);
    if (depthSwapchain && destroyDepthSwapchain)
      destroyDepthSwapchain(depthSwapchain);
    if (depthProvider && destroyDepthProvider)
      destroyDepthProvider(depthProvider);
    if (passthroughLayer != XR_NULL_HANDLE && destroyPassthroughLayer)
      destroyPassthroughLayer(passthroughLayer);
    if (passthrough != XR_NULL_HANDLE && destroyPassthrough)
      destroyPassthrough(passthrough);
    if (session != XR_NULL_HANDLE) xrDestroySession(session);
    if (instance != XR_NULL_HANDLE) xrDestroyInstance(instance);
  }
};

bool gDestroy = false;
void onAppCmd(android_app* app, int32_t cmd) {
  if (cmd == APP_CMD_DESTROY) gDestroy = true;
  (void)app;
}

}  // namespace

void android_main(android_app* androidApp) {
  androidApp->onAppCmd = onAppCmd;
  ANativeActivity_setWindowFlags(androidApp->activity,
                                 AWINDOW_FLAG_KEEP_SCREEN_ON, 0);
  XrApp xr;
  if (!xr.init(androidApp)) {
    LOGE("Falha ao inicializar OpenXR");
    return;
  }
  LOGI("RoomScaner VR iniciado");
  while (!gDestroy && !xr.quit) {
    int events = 0;
    android_poll_source* source = nullptr;
    int timeout = xr.sessionRunning ? 0 : 100;
    while (ALooper_pollAll(timeout, nullptr, &events, (void**)&source) >= 0) {
      if (source) source->process(androidApp, source);
      if (gDestroy) break;
      timeout = 0;
    }
    xr.pollEvents();
    if (xr.sessionRunning) xr.renderFrame();
  }
  xr.shutdown();
}
