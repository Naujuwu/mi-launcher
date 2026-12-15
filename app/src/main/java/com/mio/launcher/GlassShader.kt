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
uniform float2 lightDir;
uniform float lightIntensity;
uniform float dispersion;
uniform float fresnelStrength;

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

    float t = clamp(1.0 - depth / max(bevel, 1.0), 0.0, 1.0);
    float k = t * t * (3.0 - 2.0 * t);
    // El borde muestra contenido de DENTRO de la forma (comprimido hacia el
    // borde), nunca de fuera: así no se cuelan iconos de lo que hay debajo
    float2 shifted = p - n * k * strength;
    float4 col = blurDisc(shifted);

    // Chromatic dispersion is limited to the bevel band. It uses two
    // additional scene reads only where the glass edge is optically active.
    float edgeDispersion = pow(t, 2.0) *
        (1.0 - smoothstep(bevel * 0.30, bevel, depth));
    if (edgeDispersion > 0.015 && dispersion > 0.0) {
        float2 split = n * dispersion * edgeDispersion;
        float4 redSample = sampleScene(shifted + split);
        float4 blueSample = sampleScene(shifted - split);
        float amount = edgeDispersion * 0.32;
        col.r = mix(col.r, redSample.r, amount);
        col.b = mix(col.b, blueSample.b, amount);
    }

    float lum = dot(col.rgb, float3(0.299, 0.587, 0.114));
    col.rgb = mix(float3(lum), col.rgb, saturation);
    col.rgb = mix(col.rgb, float3(1.0), whiteTint);
    col.rgb *= 1.0 - brightDarkening * smoothstep(0.55, 1.0, lum);

    float2 L = normalize(lightDir);
    float frontLight = max(dot(n, L), 0.0);
    float backLight = max(dot(n, -L), 0.0);
    float lit = frontLight + 0.55 * backLight;
    float band = pow(t, 4.0);
    col.rgb += float3(
        specularStrength * band * lit * lightIntensity
    );

    // Fresnel-style rim: strongest at grazing angles, fading into the face.
    float grazing = pow(1.0 - abs(dot(n, L)), 3.0);
    float fresnel = grazing * pow(t, 2.2) * fresnelStrength;
    col.rgb += float3(fresnel * lightIntensity);

    float hair = 1.0 - smoothstep(0.0, hairW, depth);
    col.rgb += float3(
        hair * (edgeBase + edgeDirectional * lit) * lightIntensity
    );

    return half4(half3(clamp(col.rgb, 0.0, 1.0)), 1.0);
}
"""

// Botón redondo de cristal (el "−" del modo edición). No lee lo que hay
// debajo: es una cuenta de cristal clara, con tinte frío, luz en el borde y
// un filo fino, que se graba UNA vez y se reutiliza en todos los botones.
// La salida va premultiplicada.
internal const val GLASS_BEAD_AGSL = """
uniform float2 size;
uniform float radius;
uniform float hair;
uniform float2 lightDir;

half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 d = p - c;
    float dist = length(d);
    float depth = radius - dist;

    // Cobertura con borde suave de un píxel
    float cover = clamp(depth + 0.5, 0.0, 1.0);

    float2 n = dist > 0.001 ? d / dist : float2(0.0, 0.0);
    float2 L = normalize(lightDir);

    // 0 en el centro, 1 en el borde
    float t = clamp(1.0 - depth / (radius * 0.55), 0.0, 1.0);

    float lit = max(dot(n, L), 0.0) + 0.55 * max(dot(n, -L), 0.0);
    float band = pow(t, 3.0);

    // Interior casi transparente con un velo frío; luz fuerte en el borde
    float a = 0.20 + 0.50 * band * lit + 0.10 * t * t;

    // Filo fino en el contorno
    float line = 1.0 - smoothstep(0.0, hair, depth);
    a = max(a, line * 0.85);

    a = clamp(a, 0.0, 1.0) * cover;

    float3 col = mix(float3(0.80, 0.91, 1.0), float3(1.0), band);

    return half4(half3(col * a), half(a));
}
"""
