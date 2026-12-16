APP_PLATFORM := android-19
APP_STL := none

# Keep r25c for legacy Android. Larger LOAD alignment works on both 4 KiB and
# 16 KiB pages. Kept at the app level so every ndk-build shared library gets it.
APP_LDFLAGS += -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
