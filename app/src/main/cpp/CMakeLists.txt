cmake_minimum_required(VERSION 3.22.1)
project("yas_core")

add_library(yas_core SHARED
    yas_native.c
    sha256.c
    aes256ctr.c
)

# -fvisibility=hidden: only the JNIEXPORT-marked functions (explicitly
# JNICALL/JNIEXPORT) stay exported; everything else disappears from the
# dynamic symbol table. Without this, `nm -D libyas_core.so` leaks internal
# function names (e.g. "reconstruct_fw_key_material") as a roadmap for
# whoever opens the .so in Ghidra. Release-only: keep default visibility in
# debug builds so you can still debug/symbolicate crashes locally.
target_compile_options(yas_core PRIVATE
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
    # Strip absolute build-machine paths (e.g. /home/runner/work/... vs a local
    # dev path) out of any embedded debug/compile-unit info, so the SAME source
    # produces byte-identical object files regardless of which machine or
    # workspace path built them. Safe even though release .so files are already
    # stripped by AGP -- this removes the path at compile time, before stripping
    # even runs, so it can never leak through any debug-symbol-level setting.
    -ffile-prefix-map=${CMAKE_SOURCE_DIR}=.
    $<$<CONFIG:Release>:-O2>
)
target_link_options(yas_core PRIVATE
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
    # Deterministic build-id derived purely from the link output's content
    # (sha1 of the final sections), instead of the linker's platform default
    # (which on some lld versions can be a random UUID). Same input -> same
    # build-id -> same .so bytes on every build.
    -Wl,--build-id=sha1
)

find_library(log-lib log)
target_link_libraries(yas_core ${log-lib})
