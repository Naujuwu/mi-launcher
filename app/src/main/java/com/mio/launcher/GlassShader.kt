package com.mio.launcher

internal const val GLASS_AGSL = """
uniform shader content;
uniform shader bg;
uniform float2 size;
uniform float2 inset;
uniform float2 origin;
uniform float2 wall;
uniform float scale;
uniform float radius;
uniform float bevel;
uniform float strength;
uniform float blurR;
uniform float hairW;
uniform float saturation;
uniform float whiteTint;
uniform float brightDarkening;
uniform float specularStrength;
uniform float edgeBase;
uniform float edgeDirectional;
uniform float blurSamples;

float4 sampleScene(float2 p) {
    float4 c = float4(content.eval(p));
    float4 w = float4(bg.eval((p + origin + wall) / scale));
    return c + w * (1.0 - c.a);
}

float4 blurDisc(float2 p) {
    float4 sum = sampleScene(p);
    float total = 1.0;
    float samples = clamp(blurSamples, 1.0, 24.0);
    // Statically bounded loop for AGSL; lower profiles skip unused samples.
    for (int i = 0; i < 24; i++) {
        float fi = float(i) + 1.0;
        if (fi <= samples) {
            float rad = sqrt(fi / (samples + 1.0)) * blurR;
            float ang = fi * 2.39996323;
            sum += sampleScene(
                p + float2(cos(ang), sin(ang)) * rad
            );
            total += 1.0;
        }
    }
    return sum / total;
}

half4 main(float2 p) {
    float2 pl = p - inset;
    float2 c = size * 0.5;
    float2 q = abs(pl - c) - (c - float2(radius));
    float2 s = sign(pl - c);
    float outside = length(max(q, float2(0.0)));
    float sd = outside + min(max(q.x, q.y), 0.0) - radius;
    float depth = -sd;

    float2 n;
    if (outside > 0.0) {
        n = s * (max(q, float2(0.0)) / outside);
    } else if (q.x > q.y) {
        n = float2(s.x, 0.0);
    } else {
        n = float2(0.0, s.y);
    }

    float t = clamp(1.0 - depth / bevel, 0.0, 1.0);
    float k = t * t * (3.0 - 2.0 * t);
    float2 shifted = p + n * k * strength;
    float4 col = blurDisc(shifted);

    float lum = dot(col.rgb, float3(0.299, 0.587, 0.114));
    col.rgb = mix(float3(lum), col.rgb, saturation);
    col.rgb = mix(col.rgb, float3(1.0), whiteTint);
    col.rgb *= 1.0 - brightDarkening * smoothstep(0.55, 1.0, lum);

    float2 L = normalize(float2(-0.6, -0.8));
    float lit = max(dot(n, L), 0.0) +
        0.55 * max(dot(n, -L), 0.0);
    float band = pow(t, 4.0);
    col.rgb += float3(specularStrength * band * lit);

    float hair = 1.0 - smoothstep(0.0, hairW, depth);
    col.rgb += float3(hair * (edgeBase + edgeDirectional * lit));

    return half4(half3(clamp(col.rgb, 0.0, 1.0)), 1.0);
}
"""
