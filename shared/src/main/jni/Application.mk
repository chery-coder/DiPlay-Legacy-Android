APP_PLATFORM := android-19
APP_STL := none

# Keep 16 KiB LOAD alignment. On 4 KiB Dalvik devices the linker protects
# GNU_RELRO up to its declared end, even when that would cross the final
# mapped LOAD page into adjacent heap memory. Round RELRO to 4 KiB here and
# let the runtime round it up to its own page size.
APP_LDFLAGS += -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=4096
