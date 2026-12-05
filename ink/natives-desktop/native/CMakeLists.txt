cmake_minimum_required(VERSION 3.24)
project(libink LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF)

option(INK_USE_SYSTEM_DEPS "Use system-installed Abseil and Protobuf packages" OFF)
option(INK_STATIC_CXX_RUNTIME "Statically link libstdc++/libgcc on Linux" OFF)

set(INK_SOURCE_DIR "" CACHE PATH "Path to google/ink source checkout")
set(LIBTESS2_SOURCE_DIR "" CACHE PATH "Path to libtess2 source checkout")

include(FetchContent)

# Pinned commits matching androidx.ink 1.1.0-alpha09 (libink.so_20260915_0128_RC00, CL 978630333).
set(INK_PINNED_COMMIT "75e01632da08f661ff3d2c4851ca874b7252632e")
set(LIBTESS2_PINNED_COMMIT "446bae6dfb4c3efb43cb2764379574dcb4f0ee6c")

if(NOT INK_SOURCE_DIR)
  FetchContent_Declare(
    google_ink
    GIT_REPOSITORY https://github.com/google/ink.git
    GIT_TAG "${INK_PINNED_COMMIT}"
    SOURCE_SUBDIR "cmake_skip_root"
  )
  FetchContent_MakeAvailable(google_ink)
  set(INK_SOURCE_DIR "${google_ink_SOURCE_DIR}")
endif()

if(NOT LIBTESS2_SOURCE_DIR)
  FetchContent_Declare(
    libtess2_src
    GIT_REPOSITORY https://github.com/memononen/libtess2.git
    GIT_TAG "${LIBTESS2_PINNED_COMMIT}"
    SOURCE_SUBDIR "cmake_skip_root"
  )
  FetchContent_MakeAvailable(libtess2_src)
  set(LIBTESS2_SOURCE_DIR "${libtess2_src_SOURCE_DIR}")
endif()

if(INK_USE_SYSTEM_DEPS)
  find_package(absl CONFIG REQUIRED)
  find_package(Protobuf CONFIG REQUIRED)
  set(_PROTOC_BIN $<TARGET_FILE:protobuf::protoc>)
  set(_PROTOBUF_LIB protobuf::libprotobuf)
  find_path(PROTOBUF_WELL_KNOWN_INCLUDE_DIR google/protobuf/descriptor.proto REQUIRED)
else()
  set(ABSL_PROPAGATE_CXX_STD ON CACHE BOOL "" FORCE)
  set(ABSL_BUILD_TESTING OFF CACHE BOOL "" FORCE)
  set(ABSL_ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
  FetchContent_Declare(
    abseil-cpp
    GIT_REPOSITORY https://github.com/abseil/abseil-cpp.git
    GIT_TAG "20260526.0"
    GIT_SHALLOW TRUE
  )
  FetchContent_MakeAvailable(abseil-cpp)

  set(protobuf_BUILD_TESTS OFF CACHE BOOL "" FORCE)
  set(protobuf_BUILD_CONFORMANCE OFF CACHE BOOL "" FORCE)
  set(protobuf_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
  set(protobuf_BUILD_PROTOC_BINARIES ON CACHE BOOL "" FORCE)
  set(protobuf_BUILD_LIBPROTOC ON CACHE BOOL "" FORCE)
  set(protobuf_INSTALL OFF CACHE BOOL "" FORCE)
  if(MSVC)
    set(protobuf_MSVC_STATIC_RUNTIME OFF CACHE BOOL "" FORCE)
  endif()
  FetchContent_Declare(
    protobuf
    GIT_REPOSITORY https://github.com/protocolbuffers/protobuf.git
    GIT_TAG "v34.0"
    GIT_SHALLOW TRUE
  )
  FetchContent_MakeAvailable(protobuf)
  set(_PROTOC_BIN $<TARGET_FILE:protobuf::protoc>)
  set(_PROTOBUF_LIB protobuf::libprotobuf)
  set(PROTOBUF_WELL_KNOWN_INCLUDE_DIR "${protobuf_SOURCE_DIR}/src")
endif()

find_package(JNI REQUIRED)

# libtess2 (header included as "libtess2/tesselator.h")
set(_LIBTESS2_INC_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated/include")
file(MAKE_DIRECTORY "${_LIBTESS2_INC_DIR}/libtess2")
configure_file(
  "${LIBTESS2_SOURCE_DIR}/Include/tesselator.h"
  "${_LIBTESS2_INC_DIR}/libtess2/tesselator.h"
  COPYONLY
)
add_library(ink_libtess2 STATIC
  "${LIBTESS2_SOURCE_DIR}/Source/bucketalloc.c"
  "${LIBTESS2_SOURCE_DIR}/Source/dict.c"
  "${LIBTESS2_SOURCE_DIR}/Source/geom.c"
  "${LIBTESS2_SOURCE_DIR}/Source/mesh.c"
  "${LIBTESS2_SOURCE_DIR}/Source/priorityq.c"
  "${LIBTESS2_SOURCE_DIR}/Source/sweep.c"
  "${LIBTESS2_SOURCE_DIR}/Source/tess.c"
)
target_include_directories(ink_libtess2 PUBLIC
  "${LIBTESS2_SOURCE_DIR}/Include"
  "${LIBTESS2_SOURCE_DIR}/Source"
  "${_LIBTESS2_INC_DIR}"
)

include("${CMAKE_CURRENT_SOURCE_DIR}/sources.cmake")

# Generate C++ sources for ink/storage/proto/*.proto
set(_PROTO_OUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/generated")
file(MAKE_DIRECTORY "${_PROTO_OUT_DIR}")

set(_INK_PROTO_CC)
set(_INK_PROTO_H)
foreach(_proto_rel IN LISTS INK_PROTO_FILES)
  string(REGEX REPLACE "\\.proto$" ".pb.cc" _pb_cc "${_proto_rel}")
  string(REGEX REPLACE "\\.proto$" ".pb.h" _pb_h "${_proto_rel}")
  set(_out_cc "${_PROTO_OUT_DIR}/${_pb_cc}")
  set(_out_h "${_PROTO_OUT_DIR}/${_pb_h}")
  add_custom_command(
    OUTPUT "${_out_cc}" "${_out_h}"
    COMMAND "${_PROTOC_BIN}"
      "--cpp_out=${_PROTO_OUT_DIR}"
      "-I${INK_SOURCE_DIR}"
      "-I${PROTOBUF_WELL_KNOWN_INCLUDE_DIR}"
      "${INK_SOURCE_DIR}/${_proto_rel}"
    DEPENDS "${INK_SOURCE_DIR}/${_proto_rel}"
    COMMENT "Generating C++ proto for ${_proto_rel}"
    VERBATIM
  )
  list(APPEND _INK_PROTO_CC "${_out_cc}")
  list(APPEND _INK_PROTO_H "${_out_h}")
endforeach()

set(_INK_CC_ABS)
foreach(_cc_rel IN LISTS INK_CC_FILES)
  list(APPEND _INK_CC_ABS "${INK_SOURCE_DIR}/${_cc_rel}")
endforeach()

add_library(ink SHARED
  ${_INK_CC_ABS}
  ${_INK_PROTO_CC}
  ${_INK_PROTO_H}
)

set_target_properties(ink PROPERTIES
  PREFIX "lib"
  OUTPUT_NAME "ink"
  CXX_VISIBILITY_PRESET "hidden"
  VISIBILITY_INLINES_HIDDEN ON
)

target_include_directories(ink PRIVATE
  "${INK_SOURCE_DIR}"
  "${_PROTO_OUT_DIR}"
  "${_LIBTESS2_INC_DIR}"
  ${JNI_INCLUDE_DIRS}
)

if(MSVC)
  target_compile_options(ink PRIVATE /utf-8 /bigobj /wd4244 /wd4267)
  # M_PI / M_SQRT2 (ink/types/numbers.h) are behind _USE_MATH_DEFINES on MSVC; NOMINMAX keeps std::min/max usable.
  target_compile_definitions(ink PRIVATE _USE_MATH_DEFINES NOMINMAX)
else()
  target_compile_options(ink PRIVATE -fno-exceptions -Wno-sign-compare)
endif()

if(APPLE)
  target_link_options(ink PRIVATE
    "-Wl,-exported_symbols_list,${CMAKE_CURRENT_SOURCE_DIR}/exported_symbols.txt"
  )
  set_property(TARGET ink APPEND PROPERTY LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/exported_symbols.txt")
elseif(UNIX)
  target_link_options(ink PRIVATE
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/jni.lds"
  )
  set_property(TARGET ink APPEND PROPERTY LINK_DEPENDS "${CMAKE_CURRENT_SOURCE_DIR}/jni.lds")
  if(INK_STATIC_CXX_RUNTIME)
    target_link_options(ink PRIVATE -static-libstdc++ -static-libgcc)
  endif()
endif()

target_link_libraries(ink PRIVATE
  ink_libtess2
  ${_PROTOBUF_LIB}
  absl::absl_check
  absl::absl_log
  absl::algorithm_container
  absl::base
  absl::bits
  absl::btree
  absl::cleanup
  absl::core_headers
  absl::flat_hash_map
  absl::flat_hash_set
  absl::function_ref
  absl::inlined_vector
  absl::log
  absl::nullability
  absl::overload
  absl::span
  absl::status
  absl::status_macros
  absl::statusor
  absl::str_format
  absl::strings
  absl::synchronization
  absl::time
)
