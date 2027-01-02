// RoomScaner VR - nucleo host-testavel: voxels, desprojecao, cor YUV e
// exportacao OBJ/PLY/glTF. Sem dependencias de Android/OpenXR/OpenGL.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>

namespace scan {

struct Vec3 { float x = 0, y = 0, z = 0; };
inline Vec3 operator+(Vec3 a, Vec3 b) { return {a.x + b.x, a.y + b.y, a.z + b.z}; }
inline Vec3 operator-(Vec3 a, Vec3 b) { return {a.x - b.x, a.y - b.y, a.z - b.z}; }
inline Vec3 operator*(Vec3 a, float s) { return {a.x * s, a.y * s, a.z * s}; }
inline float dot(Vec3 a, Vec3 b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
inline Vec3 cross(Vec3 a, Vec3 b) {
  return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x};
}
inline float length(Vec3 a) { return std::sqrt(dot(a, a)); }
inline Vec3 normalize(Vec3 a) { float l = length(a); return l > 0 ? a * (1.0f / l) : a; }

struct Quat { float x = 0, y = 0, z = 0, w = 1; };
inline Vec3 quatRotate(Quat q, Vec3 v) {
  Vec3 u{q.x, q.y, q.z};
  Vec3 t = cross(u, v) * 2.0f;
  return v + t * q.w + cross(u, t);
}
inline Quat quatConj(Quat q) { return {-q.x, -q.y, -q.z, q.w}; }

struct Color { uint8_t r = 200, g = 200, b = 200; };
struct Point { Vec3 pos; Color color; int samples = 1; };

// Desprojecao: u,v em [0,1] (v=0 topo), depthZ = distancia planar ao longo
// de -Z da camera/olho (metros), fov em radianos (esq/dir/cima/baixo,
// padrao OpenXR: esquerda e baixo negativos).
inline bool unproject(float u, float v, float depthZ, float fovL, float fovR,
                      float fovU, float fovD, Vec3& out) {
  if (!(depthZ > 0.05f) || depthZ > 12.0f) return false;
  float tx = std::tan(fovL) + u * (std::tan(fovR) - std::tan(fovL));
  float ty = std::tan(fovU) - v * (std::tan(fovU) - std::tan(fovD));
  out = {tx * depthZ, ty * depthZ, -depthZ};
  return true;
}

// Profundidade nao-linear [0,1] (GL) -> Z planar em metros.
inline float linearizeDepth(float d, float nearZ, float farZ) {
  if (d <= 0.0f || d >= 1.0f) return 0.0f;
  if (farZ < nearZ) return nearZ / (1.0f - d);  // projecao infinita
  return (nearZ * farZ) / (farZ - d * (farZ - nearZ));
}

// Grade de voxels com media de posicao e cor. Chave empacotada: indices em
// [-512,511] por eixo (com voxel de 3 cm cobre +-15 m).
class VoxelGrid {
 public:
  explicit VoxelGrid(float voxelSize = 0.03f, size_t maxVoxels = 500000)
      : size_(voxelSize), max_(maxVoxels) {}
  float voxelSize() const { return size_; }
  size_t size() const { return cells_.size(); }
  void clear() { cells_.clear(); }
  void setVoxelSize(float s) { size_ = s; clear(); }

  bool add(Vec3 p, Color c) {
    int ix = (int)std::floor(p.x / size_);
    int iy = (int)std::floor(p.y / size_);
    int iz = (int)std::floor(p.z / size_);
    if (ix < -512 || ix > 511 || iy < -512 || iy > 511 || iz < -512 || iz > 511)
      return false;
    int64_t key = ((int64_t)(ix + 512) << 20) | ((int64_t)(iy + 512) << 10) |
                  (int64_t)(iz + 512);
    auto it = cells_.find(key);
    if (it == cells_.end()) {
      if (cells_.size() >= max_) return false;
      Acc a; a.mx = p.x; a.my = p.y; a.mz = p.z;
      a.mr = c.r; a.mg = c.g; a.mb = c.b; a.n = 1;
      cells_.emplace(key, a);
      return true;
    }
    Acc& a = it->second;
    a.n++;
    float alpha = 1.0f / std::min(a.n, 32);
    a.mx += (p.x - a.mx) * alpha;
    a.my += (p.y - a.my) * alpha;
    a.mz += (p.z - a.mz) * alpha;
    a.mr += (c.r - a.mr) * alpha;
    a.mg += (c.g - a.mg) * alpha;
    a.mb += (c.b - a.mb) * alpha;
    return true;
  }

  std::vector<Point> points() const {
    std::vector<Point> out;
    out.reserve(cells_.size());
    for (auto& kv : cells_) {
      const Acc& a = kv.second;
      Point pt;
      pt.pos = {a.mx, a.my, a.mz};
      pt.color = {(uint8_t)std::clamp((int)std::lround(a.mr), 0, 255),
                  (uint8_t)std::clamp((int)std::lround(a.mg), 0, 255),
                  (uint8_t)std::clamp((int)std::lround(a.mb), 0, 255)};
      pt.samples = a.n;
      out.push_back(pt);
    }
    std::sort(out.begin(), out.end(), [](const Point& a, const Point& b) {
      if (a.pos.y != b.pos.y) return a.pos.y < b.pos.y;
      if (a.pos.x != b.pos.x) return a.pos.x < b.pos.x;
      return a.pos.z < b.pos.z;
    });
    return out;
  }

 private:
  struct Acc {
    float mx = 0, my = 0, mz = 0, mr = 0, mg = 0, mb = 0;
    int n = 0;
  };
  float size_;
  size_t max_;
  std::unordered_map<int64_t, Acc> cells_;
};

// YUV420 (BT.601 limitado, como o Camera2 entrega) -> RGB.
inline Color yuvToRgb(int y, int u, int v) {
  float yy = 1.164f * (y - 16);
  float r = yy + 1.596f * (v - 128);
  float g = yy - 0.813f * (v - 128) - 0.391f * (u - 128);
  float b = yy + 2.018f * (u - 128);
  auto cl = [](float f) { return (uint8_t)std::clamp((int)std::lround(f), 0, 255); };
  return {cl(r), cl(g), cl(b)};
}

// ---- Exportacao -----------------------------------------------------------
inline bool writeObj(const std::string& path, const std::vector<Point>& pts) {
  FILE* f = std::fopen(path.c_str(), "w");
  if (!f) return false;
  std::fprintf(f, "# RoomScaner VR - nuvem de pontos colorida (cor por vertice)\n");
  std::fprintf(f, "# %zu pontos, metros, Y para cima, origem no chao local do Quest\n",
               pts.size());
  for (auto& p : pts)
    std::fprintf(f, "v %.4f %.4f %.4f %.3f %.3f %.3f\n", p.pos.x, p.pos.y, p.pos.z,
                 p.color.r / 255.0f, p.color.g / 255.0f, p.color.b / 255.0f);
  // Pontos como elementos 'p' (alguns importadores ignoram; os vertices com
  // cor sao o dado principal). Limita para nao inflar o arquivo.
  size_t n = std::min<size_t>(pts.size(), 200000);
  for (size_t i = 1; i <= n; i++) std::fprintf(f, "p %zu\n", i);
  return std::fclose(f) == 0;
}

inline bool writePly(const std::string& path, const std::vector<Point>& pts) {
  FILE* f = std::fopen(path.c_str(), "wb");
  if (!f) return false;
  std::fprintf(f,
               "ply\nformat binary_little_endian 1.0\n"
               "comment RoomScaner VR - nuvem colorida, metros, Y para cima\n"
               "element vertex %zu\n"
               "property float x\nproperty float y\nproperty float z\n"
               "property uchar red\nproperty uchar green\nproperty uchar blue\n"
               "end_header\n",
               pts.size());
  for (auto& p : pts) {
    float xyz[3] = {p.pos.x, p.pos.y, p.pos.z};
    uint8_t rgb[3] = {p.color.r, p.color.g, p.color.b};
    std::fwrite(xyz, 4, 3, f);
    std::fwrite(rgb, 1, 3, f);
  }
  return std::fclose(f) == 0;
}

inline std::string base64(const uint8_t* data, size_t len) {
  static const char* kTbl =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  std::string out;
  out.reserve((len + 2) / 3 * 4);
  for (size_t i = 0; i < len; i += 3) {
    uint32_t v = data[i] << 16;
    if (i + 1 < len) v |= data[i + 1] << 8;
    if (i + 2 < len) v |= data[i + 2];
    out += kTbl[(v >> 18) & 63];
    out += kTbl[(v >> 12) & 63];
    out += (i + 1 < len) ? kTbl[(v >> 6) & 63] : '=';
    out += (i + 2 < len) ? kTbl[v & 63] : '=';
  }
  return out;
}

// glTF 2.0 com buffer embutido (data URI), primitiva POINTS com COLOR_0.
inline bool writeGltf(const std::string& path, const std::vector<Point>& pts) {
  if (pts.empty()) return false;
  std::vector<uint8_t> buf;
  buf.reserve(pts.size() * 24);
  Vec3 mn = pts[0].pos, mx = pts[0].pos;
  for (auto& p : pts) {
    float xyz[3] = {p.pos.x, p.pos.y, p.pos.z};
    const uint8_t* b = (const uint8_t*)xyz;
    buf.insert(buf.end(), b, b + 12);
    mn.x = std::min(mn.x, p.pos.x); mn.y = std::min(mn.y, p.pos.y);
    mn.z = std::min(mn.z, p.pos.z);
    mx.x = std::max(mx.x, p.pos.x); mx.y = std::max(mx.y, p.pos.y);
    mx.z = std::max(mx.z, p.pos.z);
  }
  size_t colorOffset = buf.size();
  for (auto& p : pts) {
    float rgb[3] = {p.color.r / 255.0f, p.color.g / 255.0f, p.color.b / 255.0f};
    const uint8_t* b = (const uint8_t*)rgb;
    buf.insert(buf.end(), b, b + 12);
  }
  FILE* f = std::fopen(path.c_str(), "w");
  if (!f) return false;
  std::fprintf(f,
      "{\"asset\":{\"version\":\"2.0\",\"generator\":\"RoomScaner VR\"},"
      "\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0,\"name\":\"scan\"}],"
      "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"COLOR_0\":1},\"mode\":0}]}],"
      "\"buffers\":[{\"byteLength\":%zu,\"uri\":\"data:application/octet-stream;base64,%s\"}],"
      "\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":%zu},"
      "{\"buffer\":0,\"byteOffset\":%zu,\"byteLength\":%zu}],"
      "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":%zu,\"type\":\"VEC3\","
      "\"min\":[%.4f,%.4f,%.4f],\"max\":[%.4f,%.4f,%.4f]},"
      "{\"bufferView\":1,\"componentType\":5126,\"count\":%zu,\"type\":\"VEC3\"}]}\n",
      buf.size(), base64(buf.data(), buf.size()).c_str(), colorOffset, colorOffset,
      buf.size() - colorOffset, pts.size(), mn.x, mn.y, mn.z, mx.x, mx.y, mx.z,
      pts.size());
  return std::fclose(f) == 0;
}

}  // namespace scan
