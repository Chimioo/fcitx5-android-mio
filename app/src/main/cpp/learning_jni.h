/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#ifndef FCITX5_ANDROID_LEARNING_JNI_H
#define FCITX5_ANDROID_LEARNING_JNI_H

#include <jni.h>

#include <cstdint>
#include <string>

namespace fcitx {
class Instance;
class AddonInstance;
} // namespace fcitx

namespace mio::learning_jni {

#ifdef MIO_ENABLE_SMART_LEARNING
void onJniLoad(JavaVM *jvm);
void onBindRuntime(fcitx::Instance *instance, fcitx::AddonInstance *frontend);
void onRegisterCallbacks(fcitx::AddonInstance *androidfrontend);
void onAppChanged(const std::string &pkgName);
void onCapFlagsChanged(uint64_t flags);
void onImChanged();
void onAddonSubConfigChanged(const std::string &addonName);
void onReset();
#else
inline void onJniLoad(JavaVM *) {}
inline void onBindRuntime(fcitx::Instance *, fcitx::AddonInstance *) {}
inline void onRegisterCallbacks(fcitx::AddonInstance *) {}
inline void onAppChanged(const std::string &) {}
inline void onCapFlagsChanged(uint64_t) {}
inline void onImChanged() {}
inline void onAddonSubConfigChanged(const std::string &) {}
inline void onReset() {}
#endif

} // namespace mio::learning_jni

#endif // FCITX5_ANDROID_LEARNING_JNI_H
