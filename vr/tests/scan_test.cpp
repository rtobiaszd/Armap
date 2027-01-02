// Testes host do nucleo: g++ -std=c++17 -I app/src/main/cpp tests/scan_test.cpp -o /tmp/scan_test && /tmp/scan_test
#include "scan_core.hpp"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <sstream>
using namespace scan;
static bool near(float a, float b, float e = 1e-4f) { return std::fabs(a - b) < e; }
int main() {
  // Desprojecao: centro a 2 m, fov simetrico 90 graus
  Vec3 p;
  float f = 0.7853981f;
  assert(unproject(0.5f, 0.5f, 2.0f, -f, f, f, -f, p));
  assert(near(p.x, 0) && near(p.y, 0) && near(p.z, -2));
  assert(unproject(1.0f, 0.0f, 2.0f, -f, f, f, -f, p));
  assert(near(p.x, 2, 1e-3f) && near(p.y, 2, 1e-3f));
  assert(!unproject(0.5f, 0.5f, 0.0f, -f, f, f, -f, p));
  assert(!unproject(0.5f, 0.5f, 99.0f, -f, f, f, -f, p));
  // Linearizacao: d do plano near/far e meio
  assert(near(linearizeDepth(0.0f, 0.1f, 10.0f), 0.0f));
  float dMid = (10.0f * (1.0f - 0.1f / 1.0f)) / (10.0f - 0.1f);  // z=1m
  assert(near(linearizeDepth(dMid, 0.1f, 10.0f), 1.0f, 1e-3f));
  assert(near(linearizeDepth(0.5f, 0.1f, 0.05f), 0.2f, 1e-3f));  // infinito
  // Voxel: mesmo voxel funde e media cor; voxel vizinho separa
  VoxelGrid g(0.03f);
  g.add({0.001f, 1.0f, -1.0f}, {255, 0, 0});
  g.add({0.002f, 1.0f, -1.0f}, {0, 0, 255});
  g.add({0.10f, 1.0f, -1.0f}, {0, 255, 0});
  assert(g.size() == 2);
  auto pts = g.points();
  bool foundMix = false;
  for (auto& pt : pts)
    if (pt.samples == 2) { foundMix = pt.color.r > 100 && pt.color.b > 100; }
  assert(foundMix);
  g.clear(); assert(g.size() == 0);
  // YUV: branco e preto aproximados
  Color w = yuvToRgb(235, 128, 128), b = yuvToRgb(16, 128, 128);
  assert(w.r > 250 && b.r < 5);
  Color red = yuvToRgb(81, 90, 240);
  assert(red.r > 200 && red.g < 60);
  // Exportacao
  VoxelGrid g2(0.03f);
  for (int i = 0; i < 50; i++)
    g2.add({i * 0.05f, 1.0f, -2.0f}, {(uint8_t)(i * 5), 100, 200});
  auto pts2 = g2.points();
  assert(writeObj("/tmp/scan_test.obj", pts2));
  assert(writePly("/tmp/scan_test.ply", pts2));
  assert(writeGltf("/tmp/scan_test.gltf", pts2));
  std::ifstream obj("/tmp/scan_test.obj"); std::stringstream ss; ss << obj.rdbuf();
  assert(ss.str().find("\nv ") != std::string::npos);
  std::ifstream ply("/tmp/scan_test.ply", std::ios::binary);
  std::string head(200, 0); ply.read(&head[0], 200);
  assert(head.find("element vertex 50") != std::string::npos);
  std::ifstream gl("/tmp/scan_test.gltf"); std::stringstream gs; gs << gl.rdbuf();
  assert(gs.str().find("\"mode\":0") != std::string::npos);
  assert(gs.str().find("base64,") != std::string::npos);
  assert(base64((const uint8_t*)"abc", 3) == "YWJj");
  std::printf("scan_test OK (%zu pontos)\n", pts2.size());
  return 0;
}
