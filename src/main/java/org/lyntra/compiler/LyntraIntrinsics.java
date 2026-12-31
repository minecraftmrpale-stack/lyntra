package org.lyntra.compiler;

import java.util.HashMap;
import java.util.Map;

/**
 * Lyntra 1.1 Natural-English Intrinsic Normalizer.
 *
 * Maps human-readable spoken-English built-in function names directly to their canonical
 * zero-overhead JVM bytecode / ISO C23 SIMD intrinsics at compile time (zero runtime cost!).
 */
public final class LyntraIntrinsics {
    private static final Map<String, String> SPOKEN_TO_CANONICAL = new HashMap<String, String>();

    static {
        // Console I/O
        SPOKEN_TO_CANONICAL.put("say", "println");
        SPOKEN_TO_CANONICAL.put("show", "print");
        SPOKEN_TO_CANONICAL.put("write", "print");

        // Array & Scalar Math
        SPOKEN_TO_CANONICAL.put("length_of", "len");
        SPOKEN_TO_CANONICAL.put("count_of", "len");
        SPOKEN_TO_CANONICAL.put("size_of_array", "len");
        SPOKEN_TO_CANONICAL.put("smallest", "min");
        SPOKEN_TO_CANONICAL.put("largest", "max");
        SPOKEN_TO_CANONICAL.put("keep_between", "clamp");
        SPOKEN_TO_CANONICAL.put("limit", "clamp");
        SPOKEN_TO_CANONICAL.put("blend_numbers", "lerp");
        SPOKEN_TO_CANONICAL.put("multiply_add", "fma");
        SPOKEN_TO_CANONICAL.put("square_root", "sqrt");
        SPOKEN_TO_CANONICAL.put("fast_inv_sqrt", "rsqrt");
        SPOKEN_TO_CANONICAL.put("round_down", "floor_i32");
        SPOKEN_TO_CANONICAL.put("absolute", "abs");
        SPOKEN_TO_CANONICAL.put("choose", "select");
        SPOKEN_TO_CANONICAL.put("count_ones", "popcnt");
        SPOKEN_TO_CANONICAL.put("trailing_zeros", "ctz");
        SPOKEN_TO_CANONICAL.put("leading_zeros", "clz");
        SPOKEN_TO_CANONICAL.put("rotate_left", "rotl");
        SPOKEN_TO_CANONICAL.put("rotate_right", "rotr");
        SPOKEN_TO_CANONICAL.put("swap_bytes", "bswap");

        // Color & HDR Visuals
        SPOKEN_TO_CANONICAL.put("mix_colors", "color_mix");
        SPOKEN_TO_CANONICAL.put("blend_colors", "color_mix");
        SPOKEN_TO_CANONICAL.put("shade_color", "color_shade");
        SPOKEN_TO_CANONICAL.put("saturate_color", "color_saturate");
        SPOKEN_TO_CANONICAL.put("brightness_of", "color_luma");
        SPOKEN_TO_CANONICAL.put("red_of", "color_r");
        SPOKEN_TO_CANONICAL.put("green_of", "color_g");
        SPOKEN_TO_CANONICAL.put("blue_of", "color_b");
        SPOKEN_TO_CANONICAL.put("alpha_of", "color_a");
        SPOKEN_TO_CANONICAL.put("color_from_hsl", "hsl_to_color");
        SPOKEN_TO_CANONICAL.put("tonemap_hdr", "aces_tonemap");

        // Spatial, Hash & Voxel Specialist Intrinsics
        SPOKEN_TO_CANONICAL.put("hash_64", "wyhash64");
        SPOKEN_TO_CANONICAL.put("morton_2d", "morton2d");
        SPOKEN_TO_CANONICAL.put("morton_3d", "morton3d");
        SPOKEN_TO_CANONICAL.put("flood_bits_64", "swar_flood64");
        SPOKEN_TO_CANONICAL.put("vertex_ao", "ao_vertex");
        SPOKEN_TO_CANONICAL.put("slope_sunlight", "normal_shade");

        // Off-Heap & Scratch Arena (requires unsafe / lowlevel)
        SPOKEN_TO_CANONICAL.put("save_arena", "arena_mark");
        SPOKEN_TO_CANONICAL.put("borrow_arena", "arena_alloc");
        SPOKEN_TO_CANONICAL.put("release_arena", "arena_reset");
        SPOKEN_TO_CANONICAL.put("null_pointer", "ptr_null");
        SPOKEN_TO_CANONICAL.put("is_null", "ptr_is_null");
    }

    private LyntraIntrinsics() {
    }

    public static String normalize(String name) {
        if (name == null) return null;
        String mapped = SPOKEN_TO_CANONICAL.get(name);
        return mapped != null ? mapped : name;
    }
}
