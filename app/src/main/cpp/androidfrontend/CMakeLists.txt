# SPDX-License-Identifier: LGPL-2.1-or-later
# SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
# Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later
add_definitions(-DFCITX_GETTEXT_DOMAIN=\"fcitx5-android\")

set(ANDROIDFRONTEND_SRCS androidfrontend.cpp)
if(MIO_ENABLE_SMART_LEARNING)
    list(APPEND ANDROIDFRONTEND_SRCS androidfrontend_learning.cpp)
endif()

add_library(androidfrontend MODULE ${ANDROIDFRONTEND_SRCS})
target_link_libraries(androidfrontend Fcitx5::Core)
if(MIO_ENABLE_SMART_LEARNING)
    target_compile_definitions(androidfrontend PRIVATE MIO_ENABLE_SMART_LEARNING)
endif()

configure_file(androidfrontend.conf.in.in androidfrontend.conf.in @ONLY)
fcitx5_translate_desktop_file(${CMAKE_CURRENT_BINARY_DIR}/androidfrontend.conf.in androidfrontend.conf)
install(FILES "${CMAKE_CURRENT_BINARY_DIR}/androidfrontend.conf"
        DESTINATION "${FCITX_INSTALL_PKGDATADIR}/addon"
        COMPONENT config)