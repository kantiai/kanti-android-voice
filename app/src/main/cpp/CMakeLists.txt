cmake_minimum_required(VERSION 3.22.1)
project(kanti C)

add_library(kanti SHARED kanti_jni.c second.c engine/kt.c engine/g2p.c sonic/sonic.c)
target_include_directories(kanti PRIVATE engine sonic .)
target_compile_definitions(kanti PRIVATE KT_LOAD "KT_WEIGHTS=\"kt_weights.h\"")

# -ffp-contract=off keeps every sample the same as on a computer. Do not add -ffast-math.
target_compile_options(kanti PRIVATE -std=gnu11 -O3 -ffp-contract=off -fvisibility=hidden -ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=. -Wall)
target_link_options(kanti PRIVATE -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wl,--build-id=none)
target_link_libraries(kanti PRIVATE m)
