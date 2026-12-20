package com.mio.launcher

// Cristal líquido: la lente de "Liquid Glass UI" (runtime.ts del repo, MIT)
// llevada a AGSL, con la misma interfaz de uniforms que ya usa el launcher
// (HomeViewGlass, HomeViewSearch y LiquidGlassEngine no cambian).
//
// Del original: perfil del bisel, normal, refracción solo en el borde,
// reflejo superior, sombreado interior, luz de borde con fresnel y cáustica.
// Del launcher se conservan: escena (content) + fondo (bg), desenfoque en
// disco, saturación/tinte/oscurecido y el filo fino del borde.
//
// v3: refracción más fina y contenida (banda del 62 % del bisel, curva más
// cerrada, menos estiramiento vertical y pliegue más suave): el interior
// queda limpio y solo se curva el filo, sin las cuñas de las esquinas.
//
// v2 (refracción estilo iOS 26): lente más ancha y curva (el fondo se
// dobla de forma visible en todo el bisel, no solo en el filo), luz de borde
// teñida con el color de lo que hay debajo (rim azulado sobre fondos azules),
// luz también en la cara opuesta y un brillo interior suave en el bisel.
//
// Mapeo de uniforms:
//  bevel            -> 1 unidad de diseño = bevel / 50.4 px (la lente escala
//                      con la superficie, como en el original)
//  strength         -> refracción máxima en px (en el borde)
//  blurR            -> desenfoque en el borde (el centro usa bodyBlur)
//  specularStrength -> intensidad de la luz de borde (0.16 = la del original)
//  fresnelStrength  -> fresnel (0.09 = el del original)
//  lightDir         -> hacia dónde se inclina la luz del borde
//  lightIntensity   -> multiplica luz de borde y filo (0.62 = neutro)
//  edgeBase/edgeDirectional/hairW -> filo fino del borde
//  dispersion       -> dispersión cromática (px), muy contenida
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
// Desenfoque del interior respecto al del borde (nivel Clear <-> Tinted)
uniform float bodyBlur;

const float BEVEL_DU = 50.4;
const float GAMMA = 0.4545454;
const float TOP_REFL = 0.3;
const float INNER = 0.1;
const float CAUSTIC = 0.08;
const float LEAN = 0.4;
// 0 = luz de borde blanca; 1 = del color de lo que hay debajo
const float RIM_TINT = 0.5;
// Luz tenue en la cara opuesta a la luz (iOS 26 ilumina ambos lados)
const float RIM_OPP = 0.55;
// Brillo suave dentro del bisel, donde más se nota la refracción
const float BEVEL_GLOW = 0.03;
// Curvatura de la lente: mayor = refracción más concentrada en el borde
// (v3: más alta, el interior queda limpio y solo se curva el filo, como iOS)
const float LENS_POW = 2.0;
// Ancho de la lente respecto al bisel (v3: banda más fina, antes 1.0)
const float LENS_WIDTH = 0.62;
// Refracción extra en los lados de arriba/abajo (el desplazamiento vertical
// se nota menos que el horizontal sobre un fondo liso)
const float ANISO = 0.15;
// Pliegue en el filo: el contenido se comprime justo en el borde
const float FOLD = 0.15;
// Peso del filo fino del borde
const float HAIR_GAIN = 0.6;

float sstep(float a, float b, float x) {
    float t = clamp((x - a) / (b - a), 0.0, 1.0);
    return t * t * (3.0 - 2.0 * t);
}

// Distancia con signo a un rectángulo redondeado (negativa dentro)
float sdRound(float2 pt, float2 hf, float r) {
    float2 q = abs(pt) - hf + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

// Altura del bisel: 0 en el borde, 1 en el centro plano
float bevelH(float2 pt, float2 hf, float r) {
    float d = sdRound(pt, hf, r);
    float t = clamp(-d / BEVEL_DU, 0.0, 1.0);
    float a = 1.0 - pow(t, 0.7142857);
    return sqrt(max(1.0 - a * a, 0.0));
}

float4 sampleScene(float2 p) {
    float4 c = float4(content.eval(p));
    float4 w = float4(bg.eval((p + origin + wall) / scale));
    return c + w * (1.0 - c.a);
}

float4 blurDisc(float2 p, float rad) {
    float4 sum = sampleScene(p);
    if (rad < 0.5) {
        return sum;
    }
    float total = 1.0;
    float samples = clamp(blurSamples, 1.0, 24.0);
    // Statically bounded loop for AGSL; lower profiles skip unused samples.
    for (int i = 0; i < 24; i++) {
        float fi = float(i) + 1.0;
        if (fi <= samples) {
            float rr = sqrt(fi / (samples + 1.0)) * rad;
            float ang = fi * 2.39996323;
            sum += sampleScene(
                p + float2(cos(ang), sin(ang)) * rr
            );
            total += 1.0;
        }
    }
    return sum / total;
}

half4 main(float2 p) {
    // Todo el modelo de la lente va en unidades de diseño
    float unit = max(bevel, 1.0) / BEVEL_DU;
    float2 cen = size * 0.5;
    float2 lp = (p - inset - cen) / unit;
    float2 hf = cen / unit;
    float r = radius / unit;

    float dist = sdRound(lp, hf, r);

    // Normal del campo de alturas del bisel
    float h = bevelH(lp, hf, r);
    float hx = bevelH(lp + float2(1.25, 0.0), hf, r);
    float hy = bevelH(lp + float2(0.0, 1.25), hf, r);
    float3 normal = normalize(
        float3(-(float2(hx - h, hy - h) / 1.25) * 42.0, 1.0)
    );
    float depthK = clamp(1.0 - h, 0.0, 1.0);
    float edge = sstep(BEVEL_DU * 0.35, 0.0, -dist);

    // Dirección hacia fuera del borde (en la diagonal plana la pendiente es
    // 0: sin dirección)
    float dx = sdRound(lp + float2(1.25, 0.0), hf, r);
    float dy = sdRound(lp + float2(0.0, 1.25), hf, r);
    float2 slope = float2(dx - dist, dy - dist);
    float2 sdfDir = dot(slope, slope) > 0.0
        ? normalize(slope)
        : float2(0.0);

    float up = clamp(-sdfDir.y, 0.0, 1.0);
    float left = clamp(-sdfDir.x, 0.0, 1.0);
    float right = clamp(sdfDir.x, 0.0, 1.0);
    float down = clamp(sdfDir.y, 0.0, 1.0);

    // Refracción de lente: el desplazamiento es máximo en el borde y baja
    // suave por TODO el bisel, así el fondo se curva como en iOS 26. Muestra
    // contenido de DENTRO de la forma (comprimido hacia el borde), nunca de
    // fuera
    float bandT = clamp(-dist / BEVEL_DU, 0.0, 1.0);
    // max(): pow(0, y) no está definido en todas las GPU y dejaba el
    // centro plano de las superficies en negro
    // La lente no pasa de la profundidad del radio de la esquina: más abajo
    // la dirección del borde cambia de golpe (diagonales) y salían
    // "cuñas" oscuras en iconos y widgets
    float lensW = min(BEVEL_DU, r * 0.9) * LENS_WIDTH;
    float lensT = clamp(-dist / lensW, 0.0, 1.0);
    float lensBase = 1.0 - sstep(0.0, 1.0, lensT);
    float lens = pow(max(lensBase, 0.0001), LENS_POW);
    lens = lens * step(0.0002, lensBase);
    float foldK = 1.0 - sstep(0.0, 0.2, lensT);
    lens += FOLD * foldK * foldK;
    // Y el desplazamiento nunca pasa de una fracción de esa profundidad
    float lensPx = min(strength, 0.42 * lensW * unit);
    float2 shifted = p - sdfDir * lensPx * lens *
        (1.0 + ANISO * abs(sdfDir.y));
    float blurPx = blurR * mix(bodyBlur, 1.0, pow(edge, 1.3));
    float4 col = blurDisc(shifted, blurPx);

    // Dispersión cromática contenida, solo donde el borde es activo
    float edgeDisp = pow(edge, 1.5);
    if (edgeDisp > 0.015 && dispersion > 0.0) {
        float2 split = sdfDir * dispersion * edgeDisp;
        float4 redSample = sampleScene(shifted + split);
        float4 blueSample = sampleScene(shifted - split);
        float amount = edgeDisp * 0.32;
        col.r = mix(col.r, redSample.r, amount);
        col.b = mix(col.b, blueSample.b, amount);
    }

    float lum = dot(col.rgb, float3(0.299, 0.587, 0.114));
    col.rgb = mix(float3(lum), col.rgb, saturation);
    col.rgb = mix(col.rgb, float3(1.0), whiteTint);
    col.rgb *= 1.0 - brightDarkening * smoothstep(0.55, 1.0, lum);

    float3 glass = col.rgb;

    // Color de la luz de borde: el de lo que hay debajo, normalizado al
    // máximo (conserva el tono y lo lleva a brillo pleno). Sobre negro, blanco
    float mx = max(max(col.r, col.g), col.b);
    float3 rimBase = mix(
        float3(1.0),
        clamp(col.rgb / max(mx, 0.08), 0.0, 1.0),
        step(0.08, mx)
    );
    float3 rimTone = mix(float3(1.0), rimBase, RIM_TINT);

    // Reflejo superior
    float nx = lp.x / hf.x;
    float topK = sstep(0.75, -0.05, lp.y / hf.y) *
        (nx * -0.12 + 1.0) * TOP_REFL * 0.6 + 0.02;
    glass *= pow(
        clamp(float3(1.0) - float3(1.0, 1.0, 0.72) * topK, 0.0, 1.0),
        float3(GAMMA)
    );

    // Sombreado interior
    float s1 = sstep(BEVEL_DU * -0.19, BEVEL_DU * -0.024, dist) *
        (up + left * 0.6 + right * 0.3 + down * 0.15) * INNER;
    glass *= pow(clamp(1.0 - s1 * 2.2, 0.0, 1.0), GAMMA);

    float s2 = sstep(BEVEL_DU * -0.73, BEVEL_DU * -0.13, dist) *
        left * INNER;
    glass *= pow(clamp(1.0 - s2 * 2.0, 0.0, 1.0), GAMMA);

    float band = (dist + BEVEL_DU * 0.45) / (BEVEL_DU * 0.26);
    float s3 = exp(-band * band) *
        (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * INNER;
    glass *= pow(clamp(1.0 - s3 * 1.5, 0.0, 1.0), GAMMA);

    // Luz de borde + fresnel (la luz se inclina hacia lightDir)
    float2 L = normalize(lightDir);
    float lightCos = dot(sdfDir, L);
    float facing = clamp(lightCos, 0.0, 1.0);
    float away = clamp(-lightCos, 0.0, 1.0);

    float3 rimCol = mix(
        float3(1.0),
        mix(
            float3(0.82, 0.9, 1.08),
            float3(1.2, 0.95, 0.78),
            sstep(0.1, -0.5, nx)
        ),
        down * 0.6
    );
    rimCol = mix(
        rimCol,
        float3(0.12, 0.6, 1.2),
        mix(left, away, LEAN) * 0.85
    );
    rimCol = rimTone;

    float rimW = max(hairW * 0.3 / unit, 1.0);
    float rimLine = sstep(rimW * 1.6, 0.0, abs(dist + rimW * 1.8));
    float ly = lp.y / 30.0;
    float studio = right * right * exp(-ly * ly) * 0.9 +
        down * down * 0.2 + left * left * 0.55;
    float aimed = facing * facing * 0.9 + away * away * 0.55;
    float rimShape = mix(studio, aimed, LEAN) + RIM_OPP * away * away;
    float rimK = specularStrength * 3.4375 * (lightIntensity / 0.62);
    float fres = pow(clamp(1.0 - normal.z, 0.0, 1.0), 6.0) *
        mix(right, facing, LEAN) * (fresnelStrength * 0.2222);
    glass += rimCol * (rimLine * rimShape * rimK + fres);

    // Brillo interior del bisel
    float glowK = 1.0 - sstep(0.0, 0.55, bandT);
    float innerGlow = glowK * glowK * BEVEL_GLOW;
    glass += rimTone * innerGlow *
        (0.55 * up + 0.35 * down + 0.2 * left + 0.2 * right);

    // Cáustica
    glass += float3(1.0, 0.92, 0.86) *
        (sstep(0.72, 0.98, depthK) * down * CAUSTIC);

    // Filo fino del borde
    float lit = max(dot(sdfDir, L), 0.0) +
        0.55 * max(dot(sdfDir, -L), 0.0);
    float hair = 1.0 - sstep(0.0, hairW, -dist * unit);
    glass += rimTone * (
        hair * (edgeBase + edgeDirectional * lit) *
        lightIntensity * HAIR_GAIN
    );

    return half4(half3(clamp(glass, 0.0, 1.0)), 1.0);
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
