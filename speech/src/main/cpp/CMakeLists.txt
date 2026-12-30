cmake_minimum_required(VERSION 3.22.1)
project(whispr_engine C)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_EXTENSIONS ON)
# Debug app builds still get an optimised engine: unoptimised it is far too slow for live speech.
set(CMAKE_C_FLAGS_DEBUG "-O3 -g")
set(CMAKE_C_FLAGS_RELWITHDEBINFO "-O3 -g -DNDEBUG")

add_library(whispr_engine SHARED jni.c asr.c encoder.c decoder.c gemm.c memory.c pool.c tzf.c fbank.c vad.c lid.c mt.c)
target_compile_options(whispr_engine PRIVATE -Wall -Wextra -Werror -fvisibility=hidden
        -fno-math-errno -fno-trapping-math -ffp-contract=fast)
# CPU specific kernels live in their own files and are chosen at run time.
if (ANDROID_ABI STREQUAL "arm64-v8a")
    target_sources(whispr_engine PRIVATE kernel_dotprod.c)
    set_source_files_properties(kernel_dotprod.c PROPERTIES COMPILE_OPTIONS "-march=armv8.2-a+dotprod")
    target_compile_definitions(whispr_engine PRIVATE BL_HAVE_DOTPROD)
elseif (ANDROID_ABI STREQUAL "x86_64")
    target_sources(whispr_engine PRIVATE kernel_avx2.c)
    set_source_files_properties(kernel_avx2.c PROPERTIES COMPILE_OPTIONS "-mavx2;-mfma")
    target_compile_definitions(whispr_engine PRIVATE BL_HAVE_AVX2)
endif ()
target_link_libraries(whispr_engine m)
target_link_options(whispr_engine PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
