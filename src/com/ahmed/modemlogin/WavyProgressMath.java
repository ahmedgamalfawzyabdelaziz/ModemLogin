package com.ahmed.modemlogin;

/** Pure geometry for the wavy progress indicator, unit-testable without Android. */
final class WavyProgressMath {
    private WavyProgressMath() { }

    static float clampFraction(float value) {
        if (Float.isNaN(value)) return -1f;
        return Math.max(0f, Math.min(1f, value));
    }

    static float waveY(float x, float wavelength, float amplitude, float phase) {
        return (float) Math.sin((x / wavelength) * Math.PI * 2.0 + phase) * amplitude;
    }
}
