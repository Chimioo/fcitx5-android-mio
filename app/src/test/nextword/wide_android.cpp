#define MIO_WIDE_LIBRARY
#include "wide.cpp"
#include <jni.h>
#include <memory>

namespace {
std::unique_ptr<Predictor> predictor;
std::vector<Record> records;
} // namespace
extern "C" JNIEXPORT void JNICALL Java_org_mio_wide_Bench_load(JNIEnv *env,
                                                               jclass,
                                                               jstring path) {
  const char *p = env->GetStringUTFChars(path, nullptr);
  std::string dir(p);
  env->ReleaseStringUTFChars(path, p);
  try {
    predictor = std::make_unique<Predictor>(dir, dir + "/zh_CN.lm");
    std::ifstream in(dir + "/context-dev.txt");
    if (!in)
      throw std::runtime_error("missing dev file");
    records.clear();
    for (std::string line; std::getline(in, line) && records.size() < 30000;) {
      Record r;
      r.parse(line, predictor->e);
      records.push_back(r);
    }
    if (records.size() < 30000)
      throw std::runtime_error("incomplete replay");
  } catch (const std::exception &ex) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), ex.what());
  }
}
extern "C" JNIEXPORT jstring JNICALL Java_org_mio_wide_Bench_next(JNIEnv *env,
                                                                  jclass,
                                                                  jint index) {
  auto &p = *predictor;
  const auto &r = records.at(index);
  if (!r.i || index == 0)
    p.reset(r.user);
  p.commit(r.w);
  auto prediction = p.query(r.ref, nullptr, -1, false);
  std::string text;
  for (auto [score, id] : prediction.topic.values) {
    if (!text.empty())
      text += "  ";
    text += p.e.words[id].text;
  }
  // All words are BMP Han characters.
  return env->NewStringUTF(text.c_str());
}
