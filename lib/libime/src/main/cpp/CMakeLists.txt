# SPDX-License-Identifier: LGPL-2.1-or-later
# SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
# Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later

cmake_minimum_required(VERSION 3.18)

project(fcitx5-android-lib-fcitx5-chinese-addons VERSION ${VERSION_NAME})

# For reproducible build
add_link_options("LINKER:--hash-style=gnu,--build-id=none")

# prefab dependency
find_package(fcitx5 REQUIRED CONFIG)
get_target_property(FCITX5_CMAKE_MODULES fcitx5::cmake INTERFACE_INCLUDE_DIRECTORIES)
set(CMAKE_MODULE_PATH ${FCITX5_CMAKE_MODULES} ${CMAKE_MODULE_PATH})

find_package(ECM MODULE)

# libime finds Fcitx5Utils in CONFIG mode: https://github.com/fcitx/libime/commit/16bd90df7daa94aee92e5106a513c4aeb5c4ced5
set(Fcitx5Utils_DIR ${FCITX5_CMAKE_MODULES})
find_package(Fcitx5Utils CONFIG)

# dummy target to export src/main/cpp/cmake
add_custom_target(cmake)

# prebuilt boost
list(APPEND CMAKE_FIND_ROOT_PATH "${PREBUILT_DIR}/boost/${ANDROID_ABI}/lib/cmake")
find_package(Boost 1.87.0 REQUIRED COMPONENTS iostreams CONFIG)
add_compile_definitions("BOOST_ALL_NO_EMBEDDED_GDB_SCRIPTS")

# prebuilt zstd
set(zstd_DIR "${PREBUILT_DIR}/zstd/${ANDROID_ABI}/lib/cmake/zstd")
find_package(zstd)
add_library(PkgConfig::ZSTD ALIAS zstd::libzstd_static)

set(LIBIME_INSTALL_PKGDATADIR table)
option(ENABLE_TEST "" OFF)
option(MIO_ENABLE_SMART_LEARNING "Enable SmartQwerty and Smart Learning" ON)
add_subdirectory(libime)
if(MIO_ENABLE_SMART_LEARNING AND DEFINED MIO_SEMANTIC_DIM)
    if(NOT MIO_SEMANTIC_DIM MATCHES "^(24|64|128)$")
        message(FATAL_ERROR "Unsupported semantic vector width")
    endif()
    set_property(SOURCE libime/src/libime/pinyin/pinyinusertwin.cpp
        TARGET_DIRECTORY IMEPinyin APPEND PROPERTY COMPILE_DEFINITIONS
        "MIO_SEMANTIC_DIM=${MIO_SEMANTIC_DIM}")
endif()
# kenlm/util/exception.hh uses __FILE__ macro
target_compile_options(kenlm PRIVATE "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}/libime/src/libime/core/kenlm=.")
