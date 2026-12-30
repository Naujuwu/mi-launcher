package com.mio.launcher

// Cristal líquido: lente convexa de 24 dp en el borde (refracción y
// dispersión de color), luz arriba a la izquierda, velo oscuro y filo.
// La interfaz de uniforms del launcher se mantiene; los que no usa esta
// receta quedan declarados para no tocar a quien los asigna.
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
uniform float bodyBlur;
// Píxeles por dp
uniform float dens;
// 1 = nivel de cristal por defecto
uniform float blurK;
// Opacidad del velo
uniform float veil;

float4 wallAt(float2 p) {
    return float4(bg.eval((p + origin + wall) / scale));
}

// El fondo de pantalla llega nítido: se desenfoca aquí. La escena (content)
// ya llega desenfocada
float4 wallBlur(float2 p, float rad) {
    float4 sum = wallAt(p);
    float total = 1.0;
    float samples = clamp(blurSamples + 6.0, 1.0, 24.0);
    for (int i = 0; i < 24; i++) {
        float fi = float(i) + 1.0;
        if (fi <= samples) {
            float rr = sqrt(fi / (samples + 1.0)) * rad;
            float ang = fi * 2.39996323;
            sum += wallAt(p + float2(cos(ang), sin(ang)) * rr);
            total += 1.0;
        }
    }
    return sum / total;
}

half4 main(float2 p) {
    float2 c = p - inset - size * 0.5;
    float r = min(radius, min(size.x, size.y) * 0.5);
    float2 q = abs(c) - (size * 0.5 - float2(r));
    float dist = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;

    // Lente: ancho del borde curvo que dobla la imagen
    float halfMin = min(size.x, size.y) * 0.5;
    float bezel = max(min(24.0 * dens, halfMin), 1.0);

    // La normal usa esquinas al menos tan anchas como la lente, así no se
    // marca una diagonal en las esquinas
    float nr = min(max(r, bezel), halfMin);
    float2 qn = abs(c) - (size * 0.5 - float2(nr));
    float2 n = (qn.x > 0.0 && qn.y > 0.0)
        ? normalize(qn)
        : (qn.x > qn.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
    n *= sign(c);

    // Perfil de cristal convexo: plano en el centro, curva fuerte en el borde
    float t = clamp(1.0 + dist / bezel, 0.0, 1.0);
    float bend = 1.0 - sqrt(max(1.0 - t * t, 0.0));
    float2 at = p - n * (bend * bezel * 0.7);

    // En el borde se desenfoca menos para que la refracción se vea
    float rad = 4.0 * dens * blurK * (1.0 - 0.75 * t);

    float4 col = float4(content.eval(at));
    if (col.a < 0.999) {
        col += wallBlur(at, rad) * (1.0 - col.a);
    }

    // Dispersión de color en el borde, como un cristal real
    if (t > 0.35) {
        float2 off = n * (t * t * t * 3.0 * dens);
        float4 base = float4(content.eval(at));
        float4 red = float4(content.eval(at - off));
        float4 blue = float4(content.eval(at + off));
        float3 mid = base.rgb + wallAt(at).rgb * (1.0 - base.a);
        col.r += red.r + wallAt(at - off).r * (1.0 - red.a) - mid.r;
        col.b += blue.b + wallAt(at + off).b * (1.0 - blue.a) - mid.b;
    }

    float3 glass = col.rgb;

    // Luz de la lente
    float side = dot(n, float2(-0.707, -0.707));
    glass += float3(pow(t, 5.0) * side * side * 0.14);

    // Velo oscuro
    glass = mix(glass, float3(40.0, 40.0, 45.0) / 255.0, veil);

    // Brillo superior
    float y = c.y + size.y * 0.5;
    float x = c.x + size.x * 0.5;
    glass = mix(glass, float3(1.0),
        (7.0 / 255.0) * clamp(1.0 - y / (size.y * 0.55), 0.0, 1.0));

    // Filo: negro a los lados, blanco arriba y abajo. Sin filo propio
    // (hairW casi 0) lo dibuja quien llama
    if (hairW > 0.01) {
        float rim = clamp(1.0 + dist / (1.3 * dens), 0.0, 1.0);
        float sideFade = min(24.0 * dens, size.x * 0.5);
        float dark = clamp(1.0 - min(x, size.x - x) / sideFade, 0.0, 1.0);
        glass = mix(glass, float3(0.0), rim * dark * (150.0 / 255.0));
        float edgeFade = min(16.0 * dens, size.y * 0.5);
        float light = clamp(1.0 - min(y, size.y - y) / edgeFade, 0.0, 1.0);
        glass = mix(glass, float3(1.0), rim * light * (70.0 / 255.0));
    }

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
