# TipsTopNetwork redesign — Direct JNI bridge.
# Builds libdirect_jni.so from the repo's core/direct/android/jni.cpp
# (AGPL-3.0-only, Floxu1; see NOTICE.md) linking the CI-packaged
# libDirect.so in ../jniLibs/<abi>/. Same shape as the current app's
# app/src/main/cpp/CMakeLists.txt, including 16 KB page-size options.
cmake_minimum_required(VERSION 3.22.1)
project(tipstopnetwork_direct_jni)

set(JNI_LIBS "${CMAKE_CURRENT_LIST_DIR}/../jniLibs")
set(DIRECT_SO "${JNI_LIBS}/${ANDROID_ABI}/libDirect.so")
# cpp -> main -> src -> app -> android -> tipstopnetwork-redesign -> repo root
set(JNI_CPP "${CMAKE_CURRENT_LIST_DIR}/../../../../../../core/direct/android/jni.cpp")

if(EXISTS "${DIRECT_SO}" AND EXISTS "${JNI_CPP}")
    add_library(Direct SHARED IMPORTED)
    set_target_properties(Direct PROPERTIES IMPORTED_LOCATION "${DIRECT_SO}")
    add_library(direct_jni SHARED "${JNI_CPP}")
    target_link_options(direct_jni PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384")
    target_link_libraries(direct_jni PRIVATE Direct)
else()
    message(WARNING "libDirect.so or core/direct/android/jni.cpp missing; "
        "libdirect_jni.so not built, Direct will fail honestly at runtime")
endif()
