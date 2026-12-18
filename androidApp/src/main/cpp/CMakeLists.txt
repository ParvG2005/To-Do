# JNI wrapper over the prebuilt llama.cpp (b13385) libraries. Gradle passes LLAMA_ANDROID: the directory that holds
# jniLibs/<abi>/ and include/ (daylight.llamaAndroid in local.properties). The prebuilt .so files are packed by Gradle
# from that same jniLibs directory; only this wrapper is built here.
cmake_minimum_required(VERSION 3.22)
project(daylight_llm CXX)

if(NOT LLAMA_ANDROID OR NOT EXISTS "${LLAMA_ANDROID}/include/llama.h")
  message(FATAL_ERROR "LLAMA_ANDROID must point at the prebuilt llama.cpp Android output (with include/llama.h)")
endif()

foreach(lib llama ggml ggml-base)
  add_library(${lib} SHARED IMPORTED)
  set_target_properties(${lib} PROPERTIES IMPORTED_LOCATION "${LLAMA_ANDROID}/jniLibs/${ANDROID_ABI}/lib${lib}.so")
endforeach()

add_library(daylight_llm SHARED daylight_llm.cpp)
target_include_directories(daylight_llm PRIVATE "${LLAMA_ANDROID}/include")
target_compile_features(daylight_llm PRIVATE cxx_std_17)
target_compile_options(daylight_llm PRIVATE -Wall -Wno-deprecated-declarations -O2)
target_link_libraries(daylight_llm llama ggml ggml-base log android)
# 16 KB page devices (the API 37 emulator is one).
target_link_options(daylight_llm PRIVATE "-Wl,-z,max-page-size=16384")
