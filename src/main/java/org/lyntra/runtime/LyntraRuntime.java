package org.lyntra.runtime;

import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lyntra 1.0 Core Runtime — Zero-Dependency Java 8+ Off-Heap, Color & Hardware Engine.
 *
 * Capabilities:
 *  1. Off-Heap Raw Memory (`ptr` = 64-bit native address): zero JVM object headers, zero GC scan cost.
 *  2. Thread-Local 256 KB Bump-Pointer Scratch Arena (~1 ns deterministic allocation, LIFO `defer` reset).
 *  3. Bounds-Check-Free Raw Java-Array Intrinsics (`fastLoad*` / `fastStore*` via sun.misc.Unsafe).
 *  4. Dual-Backend Multi-ISA Native Silicon Dispatch (`NATIVE_READY`).
 *  5. First-Class `color` (ABGR/ARGB/HSL/Linear/sRGB/ACES/MC §0-§f) + Voxel/Spatial Packing + Console I/O.
 */
public final class LyntraRuntime {
    private static final long MAX_SINGLE_ALLOC_BYTES = 128L * 1024L * 1024L;
    private static final int SCRATCH_ARENA_BYTES = 256 * 1024;

    private static final AtomicLong LIVE_OFFHEAP_ALLOCS = new AtomicLong(0L);
    private static final AtomicLong TOTAL_OFFHEAP_ALLOCS = new AtomicLong(0L);

    public static final int NATIVE_BATCH_THRESHOLD = 96;
    public static volatile boolean NATIVE_READY = false;
    private static volatile boolean nativeDispatchForcedOff = false;
    private static volatile boolean nativeForceAllCalls = false;

    /** Lazy holder so pure safe Lyntra scripts never trigger sun.misc.Unsafe warnings on JDK 24+! */
    private static final class UnsafeHolder {
        static final Unsafe UNSAFE;
        static final long INT_ARRAY_BASE;
        static final long INT_ARRAY_SCALE;
        static final long LONG_ARRAY_BASE;
        static final long LONG_ARRAY_SCALE;
        static final long FLOAT_ARRAY_BASE;
        static final long FLOAT_ARRAY_SCALE;
        static final long DOUBLE_ARRAY_BASE;
        static final long DOUBLE_ARRAY_SCALE;

        static {
            Unsafe u = null;
            long ib = 16L, is = 4L, lb = 16L, ls = 8L, fb = 16L, fs = 4L, db = 16L, ds = 8L;
            try {
                Field f = Unsafe.class.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                u = (Unsafe) f.get(null);
                if (u != null) {
                    ib = u.arrayBaseOffset(int[].class);
                    is = u.arrayIndexScale(int[].class);
                    lb = u.arrayBaseOffset(long[].class);
                    ls = u.arrayIndexScale(long[].class);
                    fb = u.arrayBaseOffset(float[].class);
                    fs = u.arrayIndexScale(float[].class);
                    db = u.arrayBaseOffset(double[].class);
                    ds = u.arrayIndexScale(double[].class);
                }
            } catch (Throwable ignored) {
                u = null;
            }
            UNSAFE = u;
            INT_ARRAY_BASE = ib;
            INT_ARRAY_SCALE = is;
            LONG_ARRAY_BASE = lb;
            LONG_ARRAY_SCALE = ls;
            FLOAT_ARRAY_BASE = fb;
            FLOAT_ARRAY_SCALE = fs;
            DOUBLE_ARRAY_BASE = db;
            DOUBLE_ARRAY_SCALE = ds;
        }
    }

    private static final class ScratchArena {
        long baseAddr;
        long capacity;
        long offset;

        ScratchArena() {
            if (UnsafeHolder.UNSAFE != null) {
                try {
                    this.baseAddr = UnsafeHolder.UNSAFE.allocateMemory(SCRATCH_ARENA_BYTES);
                    this.capacity = SCRATCH_ARENA_BYTES;
                    this.offset = 0L;
                } catch (Throwable t) {
                    this.baseAddr = 0L;
                    this.capacity = 0L;
                }
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        protected void finalize() throws Throwable {
            long addr = this.baseAddr;
            this.baseAddr = 0L;
            if (addr != 0L && UnsafeHolder.UNSAFE != null) {
                try {
                    UnsafeHolder.UNSAFE.freeMemory(addr);
                } catch (Throwable ignored) {
                }
            }
            super.finalize();
        }
    }

    private static final ThreadLocal<ScratchArena> TL_ARENA = new ThreadLocal<ScratchArena>() {
        @Override
        protected ScratchArena initialValue() {
            return new ScratchArena();
        }
    };

    private LyntraRuntime() {
    }

    public static boolean isUnsafeAvailable() { return UnsafeHolder.UNSAFE != null; }
    public static boolean isNativeSiliconActive() { return NATIVE_READY && !nativeDispatchForcedOff; }
    public static boolean shouldDispatchNativeScalar() { return NATIVE_READY && !nativeDispatchForcedOff && nativeForceAllCalls; }
    public static boolean shouldDispatchNativeBatchChecked(int totalElements) {
        if (!NATIVE_READY || nativeDispatchForcedOff) return false;
        return nativeForceAllCalls || totalElements >= NATIVE_BATCH_THRESHOLD;
    }
    public static void setNativeDispatchForcedOff(boolean off) { nativeDispatchForcedOff = off; }
    public static void setNativeForceAllCalls(boolean force) { nativeForceAllCalls = force; }
    public static void setNativeReady(boolean ready) { NATIVE_READY = ready; }
    public static boolean strEquals(String a, String b) { return a == null ? b == null : a.equals(b); }
    public static long getLiveOffHeapAllocCount() { return LIVE_OFFHEAP_ALLOCS.get(); }
    public static long getTotalOffHeapAllocCount() { return TOTAL_OFFHEAP_ALLOCS.get(); }

    // =========================================================================
    // 0. Console I/O Intrinsics (`print` / `println`)
    // =========================================================================

    public static void printlnEmpty() { System.out.println(); }
    public static void printStr(String s) { System.out.print(s); }
    public static void printlnStr(String s) { System.out.println(s); }
    public static void printI32(int v) { System.out.print(v); }
    public static void printlnI32(int v) { System.out.println(v); }
    public static void printI64(long v) { System.out.print(v); }
    public static void printlnI64(long v) { System.out.println(v); }
    public static void printF32(float v) { System.out.print(v); }
    public static void printlnF32(float v) { System.out.println(v); }
    public static void printF64(double v) { System.out.print(v); }
    public static void printlnF64(double v) { System.out.println(v); }
    public static void printBool(boolean v) { System.out.print(v); }
    public static void printlnBool(boolean v) { System.out.println(v); }
    public static void printPtr(long p) { System.out.printf("0x%016X", p); }
    public static void printlnPtr(long p) { System.out.printf("0x%016X%n", p); }

    public static String formatColorHex(int abgr) {
        int r = abgr & 255;
        int g = (abgr >>> 8) & 255;
        int b = (abgr >>> 16) & 255;
        int a = (abgr >>> 24) & 255;
        if (a == 255) {
            return String.format("#%02X%02X%02X", r, g, b);
        }
        return String.format("#%02X%02X%02X%02X", r, g, b, a);
    }

    public static void printColor(int abgr) { System.out.print(formatColorHex(abgr)); }
    public static void printlnColor(int abgr) { System.out.println(formatColorHex(abgr)); }

    // =========================================================================
    // 1. Direct Off-Heap Native Memory
    // =========================================================================

    public static long offheapAlloc(long bytes) {
        if (UnsafeHolder.UNSAFE == null || bytes <= 0L || bytes > MAX_SINGLE_ALLOC_BYTES) return 0L;
        long aligned = (bytes + 15L) & ~15L;
        long ptr = UnsafeHolder.UNSAFE.allocateMemory(aligned);
        if (ptr != 0L) {
            LIVE_OFFHEAP_ALLOCS.incrementAndGet();
            TOTAL_OFFHEAP_ALLOCS.incrementAndGet();
        }
        return ptr;
    }

    public static void offheapFree(long ptr) {
        if (UnsafeHolder.UNSAFE != null && ptr != 0L) {
            UnsafeHolder.UNSAFE.freeMemory(ptr);
            LIVE_OFFHEAP_ALLOCS.decrementAndGet();
        }
    }

    public static void offheapZero(long ptr, long bytes) {
        if (UnsafeHolder.UNSAFE != null && ptr != 0L && bytes > 0L) UnsafeHolder.UNSAFE.setMemory(ptr, bytes, (byte) 0);
    }

    public static void offheapCopy(long srcPtr, long dstPtr, long bytes) {
        if (UnsafeHolder.UNSAFE != null && srcPtr != 0L && dstPtr != 0L && bytes > 0L) UnsafeHolder.UNSAFE.copyMemory(srcPtr, dstPtr, bytes);
    }

    // =========================================================================
    // 2. Thread-Local 256 KB Bump-Pointer Scratch Arena
    // =========================================================================

    public static long arenaMark() { return TL_ARENA.get().offset; }

    public static long arenaAlloc(long bytes) {
        if (bytes <= 0L) return 0L;
        ScratchArena a = TL_ARENA.get();
        long aligned = (bytes + 15L) & ~15L;
        if (a.baseAddr != 0L && (a.offset + aligned) <= a.capacity) {
            long ptr = a.baseAddr + a.offset;
            a.offset += aligned;
            return ptr;
        }
        return 0L;
    }

    public static void arenaReset(long mark) {
        ScratchArena a = TL_ARENA.get();
        if (mark >= 0L && mark <= a.offset) a.offset = mark;
    }

    // =========================================================================
    // 3. Raw Off-Heap Pointer Loads & Stores
    // =========================================================================

    public static int rawLoadI8(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getByte(ptr + byteOffset); }
    public static void rawStoreI8(long ptr, long byteOffset, int val) { UnsafeHolder.UNSAFE.putByte(ptr + byteOffset, (byte) val); }
    public static int rawLoadI16(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getShort(ptr + byteOffset); }
    public static void rawStoreI16(long ptr, long byteOffset, int val) { UnsafeHolder.UNSAFE.putShort(ptr + byteOffset, (short) val); }
    public static int rawLoadI32(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getInt(ptr + byteOffset); }
    public static void rawStoreI32(long ptr, long byteOffset, int val) { UnsafeHolder.UNSAFE.putInt(ptr + byteOffset, val); }
    public static long rawLoadI64(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getLong(ptr + byteOffset); }
    public static void rawStoreI64(long ptr, long byteOffset, long val) { UnsafeHolder.UNSAFE.putLong(ptr + byteOffset, val); }
    public static float rawLoadF32(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getFloat(ptr + byteOffset); }
    public static void rawStoreF32(long ptr, long byteOffset, float val) { UnsafeHolder.UNSAFE.putFloat(ptr + byteOffset, val); }
    public static double rawLoadF64(long ptr, long byteOffset) { return UnsafeHolder.UNSAFE.getDouble(ptr + byteOffset); }
    public static void rawStoreF64(long ptr, long byteOffset, double val) { UnsafeHolder.UNSAFE.putDouble(ptr + byteOffset, val); }

    // =========================================================================
    // 4. Bounds-Check-Free Java Array Access
    // =========================================================================

    public static int fastLoadI32(int[] arr, int idx) {
        return UnsafeHolder.UNSAFE != null ? UnsafeHolder.UNSAFE.getInt(arr, UnsafeHolder.INT_ARRAY_BASE + ((long) idx * UnsafeHolder.INT_ARRAY_SCALE)) : arr[idx];
    }
    public static void fastStoreI32(int[] arr, int idx, int val) {
        if (UnsafeHolder.UNSAFE != null) UnsafeHolder.UNSAFE.putInt(arr, UnsafeHolder.INT_ARRAY_BASE + ((long) idx * UnsafeHolder.INT_ARRAY_SCALE), val);
        else arr[idx] = val;
    }
    public static long fastLoadI64(long[] arr, int idx) {
        return UnsafeHolder.UNSAFE != null ? UnsafeHolder.UNSAFE.getLong(arr, UnsafeHolder.LONG_ARRAY_BASE + ((long) idx * UnsafeHolder.LONG_ARRAY_SCALE)) : arr[idx];
    }
    public static void fastStoreI64(long[] arr, int idx, long val) {
        if (UnsafeHolder.UNSAFE != null) UnsafeHolder.UNSAFE.putLong(arr, UnsafeHolder.LONG_ARRAY_BASE + ((long) idx * UnsafeHolder.LONG_ARRAY_SCALE), val);
        else arr[idx] = val;
    }
    public static float fastLoadF32(float[] arr, int idx) {
        return UnsafeHolder.UNSAFE != null ? UnsafeHolder.UNSAFE.getFloat(arr, UnsafeHolder.FLOAT_ARRAY_BASE + ((long) idx * UnsafeHolder.FLOAT_ARRAY_SCALE)) : arr[idx];
    }
    public static void fastStoreF32(float[] arr, int idx, float val) {
        if (UnsafeHolder.UNSAFE != null) UnsafeHolder.UNSAFE.putFloat(arr, UnsafeHolder.FLOAT_ARRAY_BASE + ((long) idx * UnsafeHolder.FLOAT_ARRAY_SCALE), val);
        else arr[idx] = val;
    }
    public static double fastLoadF64(double[] arr, int idx) {
        return UnsafeHolder.UNSAFE != null ? UnsafeHolder.UNSAFE.getDouble(arr, UnsafeHolder.DOUBLE_ARRAY_BASE + ((long) idx * UnsafeHolder.DOUBLE_ARRAY_SCALE)) : arr[idx];
    }
    public static void fastStoreF64(double[] arr, int idx, double val) {
        if (UnsafeHolder.UNSAFE != null) UnsafeHolder.UNSAFE.putDouble(arr, UnsafeHolder.DOUBLE_ARRAY_BASE + ((long) idx * UnsafeHolder.DOUBLE_ARRAY_SCALE), val);
        else arr[idx] = val;
    }

    // =========================================================================
    // 5. Fast Hardware Math & Off-Heap Copy Helpers
    // =========================================================================

    public static float fastRsqrtF32(float x) {
        if (x <= 0.0f) return 0.0f;
        float xhalf = 0.5f * x;
        int i = Float.floatToRawIntBits(x);
        i = 0x5f375a86 - (i >> 1);
        float y = Float.intBitsToFloat(i);
        y = y * (1.5f - xhalf * y * y);
        y = y * (1.5f - xhalf * y * y);
        return y;
    }

    public static double fastRsqrtF64(double x) {
        return x > 0.0d ? (1.0d / Math.sqrt(x)) : 0.0d;
    }

    public static void copyFloatArrayToOffHeap(float[] src, long dstPtr, int count) {
        if (UnsafeHolder.UNSAFE != null && src != null && dstPtr != 0L && count > 0) {
            UnsafeHolder.UNSAFE.copyMemory(src, UnsafeHolder.FLOAT_ARRAY_BASE, null, dstPtr, (long) count * 4L);
        }
    }

    public static void copyIntArrayFromOffHeap(long srcPtr, int[] dst, int count) {
        if (UnsafeHolder.UNSAFE != null && dst != null && srcPtr != 0L && count > 0) {
            UnsafeHolder.UNSAFE.copyMemory(null, srcPtr, dst, UnsafeHolder.INT_ARRAY_BASE, (long) count * 4L);
        }
    }

    public static void copyDoubleArrayToOffHeap(double[] src, long dstPtr, int count) {
        if (UnsafeHolder.UNSAFE != null && src != null && dstPtr != 0L && count > 0) {
            UnsafeHolder.UNSAFE.copyMemory(src, UnsafeHolder.DOUBLE_ARRAY_BASE, null, dstPtr, (long) count * 8L);
        }
    }

    // =========================================================================
    // 6. Voxel, Spatial & Visual-Quality Intrinsics
    // =========================================================================

    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }
    public static int unpackBx(long p) { return (int) (p >> 38); }
    public static int unpackBy(long p) { return (int) ((p << 52) >> 52); }
    public static int unpackBz(long p) { return (int) ((p << 26) >> 38); }

    public static long packChunkPos(int cx, int cz) {
        return ((long) cx & 0xFFFFFFFFL) | (((long) cz & 0xFFFFFFFFL) << 32);
    }
    public static long packSectionPos(int sx, int sy, int sz) {
        return (((long) sx & 0x3FFFFFL) << 42) | (((long) sz & 0x3FFFFFL) << 20) | ((long) sy & 0xFFFFFL);
    }
    public static int sectionIdx(int x, int y, int z) { return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15); }
    public static int tensorCoarse(int x, int y, int z) { return ((y >> 2) << 4) | ((z >> 2) << 2) | (x >> 2); }
    public static int tensorFine(int x, int y, int z) { return ((y & 3) << 4) | ((z & 3) << 2) | (x & 3); }
    public static int packLight(int blockLight, int skyLight) { return ((blockLight & 0xF) << 4) | ((skyLight & 0xF) << 20); }
    public static int unpackBlockLight(int packed) { return (packed >>> 4) & 0xF; }
    public static int unpackSkyLight(int packed) { return (packed >>> 20) & 0xF; }

    public static int packAbgr(int r, int g, int b, int a) {
        int cr = r < 0 ? 0 : (r > 255 ? 255 : r);
        int cg = g < 0 ? 0 : (g > 255 ? 255 : g);
        int cb = b < 0 ? 0 : (b > 255 ? 255 : b);
        int ca = a < 0 ? 0 : (a > 255 ? 255 : a);
        return cr | (cg << 8) | (cb << 16) | (ca << 24);
    }

    public static float smoothstepF32(float edge0, float edge1, float x) {
        float span = edge1 - edge0;
        if (span == 0.0f) return x >= edge1 ? 1.0f : 0.0f;
        float t = (x - edge0) / span;
        if (t <= 0.0f) return 0.0f;
        if (t >= 1.0f) return 1.0f;
        return t * t * (3.0f - 2.0f * t);
    }

    public static float srgbToLinearF32(float c) {
        if (c <= 0.0f) return 0.0f;
        if (c >= 1.0f) return 1.0f;
        return c * (c * (c * 0.305306011f + 0.682171111f) + 0.012522878f);
    }

    public static float linearToSrgbF32(float c) {
        if (c <= 0.0f) return 0.0f;
        if (c >= 1.0f) return 1.0f;
        float s1 = (float) Math.sqrt(c);
        float s2 = (float) Math.sqrt(s1);
        float s3 = (float) Math.sqrt(s2);
        float r = 0.662002687f * s1 + 0.684122060f * s2 - 0.323583601f * s3 - 0.022541147f * c;
        return r < 0.0f ? 0.0f : (r > 1.0f ? 1.0f : r);
    }

    public static float acesTonemapF32(float x) {
        if (x <= 0.0f) return 0.0f;
        float num = x * (2.51f * x + 0.03f);
        float den = x * (2.43f * x + 0.59f) + 0.14f;
        float out = num / den;
        return out < 0.0f ? 0.0f : (out > 1.0f ? 1.0f : out);
    }

    // =========================================================================
    // 7. Native `color` Type (#RRGGBB / #RRGGBBAA / Minecraft §0-§f)
    // =========================================================================

    private static final int[] MC_FORMATTING_COLORS_ABGR = new int[]{
            packAbgr(0x00, 0x00, 0x00, 255), packAbgr(0x00, 0x00, 0xAA, 255),
            packAbgr(0x00, 0xAA, 0x00, 255), packAbgr(0x00, 0xAA, 0xAA, 255),
            packAbgr(0xAA, 0x00, 0x00, 255), packAbgr(0xAA, 0x00, 0xAA, 255),
            packAbgr(0xFF, 0xAA, 0x00, 255), packAbgr(0xAA, 0xAA, 0xAA, 255),
            packAbgr(0x55, 0x55, 0x55, 255), packAbgr(0x55, 0x55, 0xFF, 255),
            packAbgr(0x55, 0xFF, 0x55, 255), packAbgr(0x55, 0xFF, 0xFF, 255),
            packAbgr(0xFF, 0x55, 0x55, 255), packAbgr(0xFF, 0x55, 0xFF, 255),
            packAbgr(0xFF, 0xFF, 0x55, 255), packAbgr(0xFF, 0xFF, 0xFF, 255)
    };

    public static int mcColor(int code) { return MC_FORMATTING_COLORS_ABGR[code & 15]; }
    public static int rgbColor(int r, int g, int b) { return packAbgr(r, g, b, 255); }
    public static int colorR(int c) { return c & 255; }
    public static int colorG(int c) { return (c >>> 8) & 255; }
    public static int colorB(int c) { return (c >>> 16) & 255; }
    public static int colorA(int c) { return (c >>> 24) & 255; }
    public static int colorSwapRb(int c) {
        return (c & 0xFF00FF00) | ((c & 0x00FF0000) >>> 16) | ((c & 0x000000FF) << 16);
    }

    public static float colorLuma(int c) {
        float r = (c & 255) * (1.0f / 255.0f);
        float g = ((c >>> 8) & 255) * (1.0f / 255.0f);
        float b = ((c >>> 16) & 255) * (1.0f / 255.0f);
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static int colorMixLinear(int a, int b, float t) {
        float u = t < 0.0f ? 0.0f : (t > 1.0f ? 1.0f : t);
        float ar = srgbToLinearF32((a & 255) * (1.0f / 255.0f));
        float ag = srgbToLinearF32(((a >>> 8) & 255) * (1.0f / 255.0f));
        float ab = srgbToLinearF32(((a >>> 16) & 255) * (1.0f / 255.0f));
        float br = srgbToLinearF32((b & 255) * (1.0f / 255.0f));
        float bg = srgbToLinearF32(((b >>> 8) & 255) * (1.0f / 255.0f));
        float bb = srgbToLinearF32(((b >>> 16) & 255) * (1.0f / 255.0f));
        float r = linearToSrgbF32(ar + (br - ar) * u);
        float g = linearToSrgbF32(ag + (bg - ag) * u);
        float bl = linearToSrgbF32(ab + (bb - ab) * u);
        int aa = (a >>> 24) & 255;
        int ba = (b >>> 24) & 255;
        int oa = (int) (aa + (ba - aa) * u + 0.5f);
        return packAbgr((int) (r * 255.0f + 0.5f), (int) (g * 255.0f + 0.5f), (int) (bl * 255.0f + 0.5f), oa);
    }

    public static int colorShadeLinear(int c, float factor) {
        float f = factor < 0.0f ? 0.0f : (factor > 4.0f ? 4.0f : factor);
        float r = linearToSrgbF32(srgbToLinearF32((c & 255) * (1.0f / 255.0f)) * f);
        float g = linearToSrgbF32(srgbToLinearF32(((c >>> 8) & 255) * (1.0f / 255.0f)) * f);
        float b = linearToSrgbF32(srgbToLinearF32(((c >>> 16) & 255) * (1.0f / 255.0f)) * f);
        return packAbgr((int) (r * 255.0f + 0.5f), (int) (g * 255.0f + 0.5f), (int) (b * 255.0f + 0.5f), (c >>> 24) & 255);
    }

    public static int colorSaturate(int c, float amount) {
        float r = (c & 255) * (1.0f / 255.0f);
        float g = ((c >>> 8) & 255) * (1.0f / 255.0f);
        float b = ((c >>> 16) & 255) * (1.0f / 255.0f);
        float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
        float nr = luma + (r - luma) * amount;
        float ng = luma + (g - luma) * amount;
        float nb = luma + (b - luma) * amount;
        return packAbgr((int) (nr * 255.0f + 0.5f), (int) (ng * 255.0f + 0.5f), (int) (nb * 255.0f + 0.5f), (c >>> 24) & 255);
    }

    public static int hslToColor(float hDeg, float s, float l) {
        float h = ((hDeg % 360.0f) + 360.0f) % 360.0f;
        float cs = s < 0.0f ? 0.0f : (s > 1.0f ? 1.0f : s);
        float cl = l < 0.0f ? 0.0f : (l > 1.0f ? 1.0f : l);
        float chroma = (1.0f - Math.abs(2.0f * cl - 1.0f)) * cs;
        float hp = h / 60.0f;
        float x = chroma * (1.0f - Math.abs((hp % 2.0f) - 1.0f));
        float m = cl - chroma * 0.5f;
        float r, g, b;
        if (hp < 1.0f) { r = chroma; g = x; b = 0.0f; }
        else if (hp < 2.0f) { r = x; g = chroma; b = 0.0f; }
        else if (hp < 3.0f) { r = 0.0f; g = chroma; b = x; }
        else if (hp < 4.0f) { r = 0.0f; g = x; b = chroma; }
        else if (hp < 5.0f) { r = x; g = 0.0f; b = chroma; }
        else { r = chroma; g = 0.0f; b = x; }
        return packAbgr((int) ((r + m) * 255.0f + 0.5f), (int) ((g + m) * 255.0f + 0.5f), (int) ((b + m) * 255.0f + 0.5f), 255);
    }

    // =========================================================================
    // 8. Lyntra 1.1 Specialist Spatial, WyHash64, SWAR64 & 3D Lighting Intrinsics
    // =========================================================================

    private static int part1By1_16(int x) {
        int v = x & 0xFFFF;
        v = (v | (v << 8)) & 0x00FF00FF;
        v = (v | (v << 4)) & 0x0F0F0F0F;
        v = (v | (v << 2)) & 0x33333333;
        v = (v | (v << 1)) & 0x55555555;
        return v;
    }

    private static int part1By2_10(int x) {
        int v = x & 0x3FF;
        v = (v | (v << 16)) & 0x030000FF;
        v = (v | (v << 8)) & 0x0300F00F;
        v = (v | (v << 4)) & 0x030C30C3;
        v = (v | (v << 2)) & 0x09249249;
        return v;
    }

    public static int morton2d(int x, int z) {
        return part1By1_16(x) | (part1By1_16(z) << 1);
    }

    public static int morton3d(int x, int y, int z) {
        return part1By2_10(x) | (part1By2_10(z) << 1) | (part1By2_10(y) << 2);
    }

    public static long wyhash64(long a, long b) {
        long x = a ^ 0xA0761D6478BD642FL;
        long y = b ^ 0xE7037ED1A0B428DBL;
        long r = x * y;
        r ^= (r >>> 32);
        r *= 0x8EBC6AF09C88C6E3L;
        return r ^ (r >>> 32);
    }

    public static long swarFlood64(long word, long availMask) {
        long expanded = word
                | ((word << 1) & 0xFFFE_FFFE_FFFE_FFFEL)
                | ((word >>> 1) & 0x7FFF_7FFF_7FFF_7FFFL)
                | (word << 16)
                | (word >>> 16);
        return expanded & availMask;
    }

    public static float aoVertex(int side1, int side2, int corner) {
        int s1 = side1 != 0 ? 1 : 0;
        int s2 = side2 != 0 ? 1 : 0;
        int c = corner != 0 ? 1 : 0;
        int level = (s1 == 1 && s2 == 1) ? 0 : (3 - (s1 + s2 + c));
        switch (level) {
            case 0: return 0.25f;
            case 1: return 0.50f;
            case 2: return 0.75f;
            default: return 1.00f;
        }
    }

    public static float normalShade(float slopeDx, float slopeDz, float lightX, float lightY, float lightZ) {
        float nx = -slopeDx * 0.25f;
        float ny = 1.0f;
        float nz = -slopeDz * 0.25f;
        float invLen = (float) (1.0 / Math.sqrt((double) (nx * nx + ny * ny + nz * nz)));
        float dot = (nx * lightX + ny * lightY + nz * lightZ) * invLen;
        if (dot < 0.0f) dot = 0.0f;
        float lit = 0.48f + 0.58f * dot;
        return lit < 0.35f ? 0.35f : (lit > 1.15f ? 1.15f : lit);
    }
}
