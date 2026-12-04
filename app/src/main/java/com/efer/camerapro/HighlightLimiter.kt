package com.efer.camerapro

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

/**
 * Limitador de luces altas.
 *
 * Por qué no "brillo promedio": en fuegos artificiales casi todo el cuadro es cielo negro,
 * así que el promedio es bajo y la cámara automática SUBE la exposición -> los fuegos se queman.
 * Aquí se mide lo más brillante del cuadro (el 0.3% más brillante, en max(R,G,B) para
 * detectar también un solo canal saturado, p.ej. un rojo intenso) y solo se actúa sobre eso:
 *
 *  - Exposición base = la que eliges tú (ISO/S en DEV + barra EV). Entre juegos se queda ahí: estable.
 *  - Si las luces pasan el "tope" -> baja rápido (ataque).
 *  - Cuando las luces bajan claramente del tope -> devuelve la exposición despacio (liberación).
 *  - Zona muerta entre 78% y 100% del tope: no hace nada (evita que la imagen "respire").
 */
class HighlightLimiter {
    var ceiling = 235          // tope en valor 0..255
    var speed = 1.0
    var precise = true         // corrige lo necesario medido, sin bajar de más y luego subir
    var precHold = 2
    var turbo = false          // usa la exposición REAL de cada cuadro: rápido y preciso, sin esperar
    var fuerza = 1.0           // 0.2..3: cuánto baja en cada paso y qué tan poca zona quemada basta para actuar            // multiplicador de ataque/liberación
    var maxReduction = 6.0     // EV máximos que se puede bajar (lo ajusta la Activity según el hardware)
    var reduction = 0.0        // EV objetivo que el limitador quiere restar
    var applied = 0.0          // EV realmente aplicado (= reduction, o suavizado hacia ella)
    var attackMult = 1.0       // perfil de la versión
    var releaseMult = 1.0
    var holdTicks = 2
    var boostOn = false        // subir exposición cuando la escena está oscura
    var boost = 0.0            // EV que se está subiendo por oscuridad
    var maxBoost = 0.0         // tope de subida (lo calcula la Activity: hasta ISO máx y S máx)
    var maxLead = 99.0

    // Adaptativo: casi quieto si la escena cambia lento, brusco solo ante un cambio brusco
    var adaptive = true
    var brusco = false         // true durante ~1 s tras detectar un cambio brusco
    var gain = 1.0             // multiplicador de todas las velocidades
    private var fastT = 0.0
    private var slowH = Double.NaN
    private var slowM = Double.NaN         // cuánto puede adelantarse el objetivo al valor aplicado (evita pasarse al suavizar)

    // mediciones del último cuadro
    var h = 0                  // nivel de luces altas (top 0.3%)
    var clip = 0.0             // fracción de píxeles saturados (>=250)
    var mean = 0.0
    var p50 = 0

    private var hold = 0

    fun reset() { reduction = 0.0; applied = 0.0; boost = 0.0; hold = 0; fastT = 0.0; slowH = Double.NaN; slowM = Double.NaN }

    fun measure(hist: IntArray, total: Int) {
        val k = max(6, (total * 0.003).toInt())
        var acc = 0
        h = 0
        for (v in 255 downTo 0) { acc += hist[v]; if (acc >= k) { h = v; break } }
        var c = 0
        for (v in 250..255) c += hist[v]
        clip = c.toDouble() / total
        var s = 0L
        acc = 0
        p50 = -1
        for (v in 0..255) {
            s += v.toLong() * hist[v]
            acc += hist[v]
            if (p50 < 0 && acc >= total / 2) p50 = v
        }
        mean = s.toDouble() / total
    }

    /**
     * Detecta cambios bruscos de la ESCENA (no de nuestra exposición): pasa h y la media a luz lineal
     * y descuenta los EV aplicados. Si la escena se aleja >1 EV de su promedio de ~1.5 s -> modo brusco 1 s.
     */
    fun detect(evNow: Double, dt: Double) {
        if (!adaptive) { gain = 1.0; brusco = false; return }
        val sh = 2.2 * log2((h + 4) / 259.0) - evNow
        val sm = 2.2 * log2((mean + 2) / 257.0) - evNow
        if (slowH.isNaN()) { slowH = sh; slowM = sm }
        val d = max(abs(sh - slowH), abs(sm - slowM))
        if (d > 1.0 || clip > 0.02) fastT = 1.0
        val a = 1 - exp(-dt / 1.5)
        slowH += (sh - slowH) * a; slowM += (sm - slowM) * a
        fastT = max(0.0, fastT - dt)
        brusco = fastT > 0
        gain = if (brusco) 1.5 else 0.25
    }

    fun step(dt: Double, frameRel: Double = Double.NaN, userEv: Double = 0.0) {
        if (hold > 0 && !(turbo && !frameRel.isNaN())) { hold--; return }          // esperar a que el cambio anterior llegue a la imagen
        val over = h >= ceiling || clip > CLIP_LIMIT / fuerza
        if (over && turbo && !frameRel.isNaN()) {
            // frameRel = EV con que se capturó ESTE cuadro (relativo a la base). Objetivo absoluto, sin pasos acumulados.
            val need = if (h < 252) (2.2 * log2(h.toDouble() / (ceiling * 0.92))).coerceIn(0.05, 3.0)
                       else (0.6 + 1.4 * min(1.0, clip * fuerza / 0.05))
            val desiredNet = userEv - (frameRel - need)
            var rest = desiredNet - (reduction - boost)
            if (rest > 0.0) {
                if (boost > 0.0) { val b = min(boost, rest); boost -= b; rest -= b }
                if (rest > 0.0) reduction = min(maxReduction, reduction + rest)
            }
            hold = 0
        } else if (over && precise) {
            // cuánto hay que bajar exactamente para que las luces queden un poco bajo el tope
            val need = if (h < 252) (2.2 * log2(h.toDouble() / (ceiling * 0.92))).coerceIn(0.05, 2.0)
                       else (0.4 + 1.2 * min(1.0, clip * fuerza / 0.05)).coerceAtMost(1.6) // saturado: estimar y volver a medir
            var rest = need
            if (boost > 0.0) { val b = min(boost, rest); boost -= b; rest -= b }   // primero deshacer la subida por oscuridad
            if (rest > 0.0) reduction = min(maxReduction, reduction + rest)
            hold = max(holdTicks, precHold)
        } else if (over) {
            val st = when {
                h >= 252 -> 0.3 + 0.7 * min(1.0, clip / 0.02)          // saturado: magnitud desconocida
                h >= ceiling -> (2.2 * log2(h.toDouble() / ceiling)).coerceIn(0.1, 0.6)
                else -> 0.15
            } * speed * attackMult * gain * fuerza
            if (boost > 0.0) {
                // primero se deshace la subida por oscuridad
                boost = max(0.0, boost - max(0.6 * speed * attackMult, st))
                hold = holdTicks
            } else if ((reduction - boost) - applied < maxLead) {
                reduction = min(maxReduction, reduction + st)
                hold = holdTicks
            }
        } else if (reduction > 0) {
            val rel = when {
                h < ceiling * 0.5 -> 0.6
                h < ceiling * 0.78 -> 0.3
                else -> 0.0
            }
            reduction = max(0.0, reduction - rel * speed * releaseMult * gain * dt)
        }
        if (!over && boostOn && reduction <= 0.01) {
            if (mean < 35 && h < ceiling * 0.85) boost = min(maxBoost, boost + 1.0 * speed * gain * dt)
            else if (mean > 80) boost = max(0.0, boost - 1.5 * speed * gain * dt)
        }
        if (!boostOn) boost = 0.0
        boost = boost.coerceIn(0.0, max(0.0, maxBoost))
        reduction = reduction.coerceIn(0.0, max(0.0, maxReduction))
    }

    companion object { const val CLIP_LIMIT = 0.0015 }
}
