cmake_minimum_required(VERSION 3.18.1)

# 象棋插件 APK 的原生引擎：与宿主随包的 libpikafish.so 同源（third-party/Pikafish +
# modules/engine/src/main/cpp/pikafish/pikafish_jni.cpp），只是换个库名、换 JNI 类名，
# 这样插件在任意宿主里都自带一份引擎，而不依赖宿主的 $pikafish。
# 构建入口 = 本目录 build-native.ps1，产物落到 src/main/jniLibs/arm64-v8a/libxiangqi_engine.so。
project(ai_js_pro_xiangqi_plugin_engine LANGUAGES CXX)
add_compile_definitions(XIANGQI_MOBILE_THERMAL)

get_filename_component(PIKAFISH_SRC
        "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third-party/Pikafish/src" ABSOLUTE)
get_filename_component(PIKAFISH_JNI_DIR
        "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../modules/engine/src/main/cpp/pikafish" ABSOLUTE)
if(NOT EXISTS "${PIKAFISH_SRC}/uci.cpp")
    message(FATAL_ERROR "Pikafish source tree is missing: ${PIKAFISH_SRC}")
endif()
if(NOT EXISTS "${PIKAFISH_JNI_DIR}/pikafish_jni.cpp")
    message(FATAL_ERROR "Shared Pikafish JNI glue is missing: ${PIKAFISH_JNI_DIR}")
endif()

file(GLOB_RECURSE PIKAFISH_ENGINE_SOURCES CONFIGURE_DEPENDS "${PIKAFISH_SRC}/*.cpp")
# universal/ 是「一份二进制多架构」专用入口；main.cpp 是命令行版 main()，
# App 进程里由 pikafish_jni.cpp 的 UCI 会话线程取代（与宿主那份构建保持一致）。
list(FILTER PIKAFISH_ENGINE_SOURCES EXCLUDE REGEX "/universal/")
list(FILTER PIKAFISH_ENGINE_SOURCES EXCLUDE REGEX "/main\\.cpp$")

# Always ship both JNI engines. The probe is a separate baseline library, so
# unsupported CPUs never load or execute the optimized engine.
function(configure_jni target optimized)
    add_library(${target} SHARED device_features.cpp
        ${PIKAFISH_JNI_DIR}/pikafish_jni.cpp ${PIKAFISH_ENGINE_SOURCES})
    target_include_directories(${target} PRIVATE "${PIKAFISH_SRC}")
    target_compile_definitions(${target} PRIVATE
        PIKAFISH_JNI_CLASS=Java_com_jdkshen_xiangqi_plugin_NativeEngine
        USE_NEON=8 USE_POPCNT IS_64BIT)
    target_compile_options(${target} PRIVATE -fPIC -O3 -Wall -fno-exceptions)
    if(optimized)
        target_compile_definitions(${target} PRIVATE USE_NEON_DOTPROD)
        target_compile_options(${target} PRIVATE -march=armv8.2-a+dotprod)
    else()
        target_compile_options(${target} PRIVATE -march=armv8-a)
    endif()
    target_compile_features(${target} PRIVATE cxx_std_17)
    target_link_options(${target} PRIVATE "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384" "$<$<CONFIG:Release>:-Wl,--strip-all>")
    target_link_libraries(${target} PRIVATE log m dl)
endfunction()
configure_jni(xiangqi_engine FALSE)
configure_jni(xiangqi_engine_dotprod TRUE)
add_library(xiangqi_cpu SHARED cpu_features.cpp)
target_compile_options(xiangqi_cpu PRIVATE -O2 -march=armv8-a)
target_link_options(xiangqi_cpu PRIVATE "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384" "$<$<CONFIG:Release>:-Wl,--strip-all>")

# Install the PIE command-line engine through Android's native-library directory.
# Node spawns it as a process (never dlopen); no executable is copied to writable
# app data. Baseline ARMv8 NEON keeps this usable without dot-product extensions.
add_executable(xiangqi_uci ${PIKAFISH_ENGINE_SOURCES} "${PIKAFISH_SRC}/main.cpp")
set_target_properties(xiangqi_uci PROPERTIES OUTPUT_NAME "libxiangqi_uci" SUFFIX ".so")
target_include_directories(xiangqi_uci PRIVATE "${PIKAFISH_SRC}")
target_compile_features(xiangqi_uci PRIVATE cxx_std_17)
target_compile_definitions(xiangqi_uci PRIVATE USE_NEON=8 USE_POPCNT IS_64BIT NNUE_EMBEDDING_OFF)
target_compile_options(xiangqi_uci PRIVATE -O3 -fno-exceptions -march=armv8-a)
target_link_options(xiangqi_uci PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384"
    "$<$<CONFIG:Release>:-Wl,--strip-all>")
target_link_libraries(xiangqi_uci PRIVATE log m dl)

add_executable(xiangqi_uci_dotprod ${PIKAFISH_ENGINE_SOURCES} "${PIKAFISH_SRC}/main.cpp")
set_target_properties(xiangqi_uci_dotprod PROPERTIES OUTPUT_NAME "libxiangqi_uci_dotprod" SUFFIX ".so")
target_include_directories(xiangqi_uci_dotprod PRIVATE "${PIKAFISH_SRC}")
target_compile_features(xiangqi_uci_dotprod PRIVATE cxx_std_17)
target_compile_definitions(xiangqi_uci_dotprod PRIVATE USE_NEON=8 USE_NEON_DOTPROD USE_POPCNT IS_64BIT NNUE_EMBEDDING_OFF)
target_compile_options(xiangqi_uci_dotprod PRIVATE -O3 -fno-exceptions -march=armv8.2-a+dotprod)
target_link_options(xiangqi_uci_dotprod PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384"
    "$<$<CONFIG:Release>:-Wl,--strip-all>")
target_link_libraries(xiangqi_uci_dotprod PRIVATE log m dl)
