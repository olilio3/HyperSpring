package com.icehome.up.cc;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import com.icehome.up.xp.XC_MethodHook;
import com.icehome.up.xp.XposedBridge;
import com.icehome.up.xp.XposedHelpers;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Línea de luz en los círculos encendidos de la tarjeta de conexiones (Wi-Fi, datos, Bluetooth…)
 * del centro de control de iOS de Kashi.
 *
 * En el iPhone un botón encendido sigue siendo cristal: lleva la misma línea clara alrededor. Los de
 * Kashi son círculos de color planos, y encima del cristal parecían pegatinas. Los apagados del iPhone
 * no la llevan, así que aquí tampoco.
 *
 * Es un trazo normal de Canvas (sin sombreador propio): son como mucho 8 círculos y apenas cuesta.
 */
final class ConnRim {
    private ConnRim() {
    }

    /** Medido en el iPhone: ~1,2 dp de ancho, algo más clara arriba y abajo que en los lados. */
    private static final float WIDTH_DP = 1.2f;
    private static final int TOP = 0xA8FFFFFF, SIDE = 0x5CFFFFFF, BOTTOM = 0x94FFFFFF;

    private static Paint paint;
    private static boolean broken;

    static void hook(ClassLoader cl) {
        Class<?> c = XposedHelpers.findClassIfExists("com.kashi.ios.IosConnView", cl);
        if (c == null) return;
        for (Method m : XposedHelpers.declaredMethods(c)) {
            if (!m.getName().equals("drawContent") || m.getParameterCount() != 1) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (broken || !Tune.ccOn || Tune.rimSym <= 0f || Tune.rimGain <= 0f) return;
                    try {
                        draw((View) p.thisObject, (Canvas) p.args[0]);
                    } catch (Throwable t) {          // otra versión del mod: se queda como estaba
                        broken = true;
                        CcGlass.once("círculos de conexiones", t);
                    }
                }
            });
        }
    }

    private static boolean flag(View v, String field) {
        return Boolean.TRUE.equals(XposedHelpers.getObjectField(v, field));
    }

    private static void draw(View v, Canvas c) {
        // Ampliada o a medio ampliar, los círculos se mueven y la lista se desplaza: ahí no se pinta.
        if (flag(v, "mExpanded") || flag(v, "mContentHidden")) return;
        if (XposedHelpers.getObjectField(v, "mFrom") != null && XposedHelpers.getFloatField(v, "mMorph") < 0.999f) return;
        List<?> refs = (List<?>) XposedHelpers.getObjectField(v, "mRefs");
        if (refs == null) return;
        if (paint == null) {
            // Degradado de -1 a 1: se dibuja un círculo de radio 1 ampliado, y vale para todos los tamaños.
            Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
            q.setStyle(Paint.Style.STROKE);
            q.setShader(new LinearGradient(0f, -1f, 0f, 1f, new int[]{TOP, SIDE, BOTTOM}, null, Shader.TileMode.CLAMP));
            paint = q;
        }
        paint.setAlpha(Math.round(255f * Math.min(1f, Tune.rimSym) * Math.min(1f, Tune.rimGain)));
        float w = WIDTH_DP * v.getResources().getDisplayMetrics().density;
        for (int i = 0; i < refs.size(); i++) {
            Object ref = refs.get(i);
            Object st = XposedHelpers.getObjectField(ref, "state");
            if (st == null || XposedHelpers.getIntField(st, "state") != 2) continue;   // 2 = encendido
            RectF r = (RectF) XposedHelpers.getObjectField(ref, "circle");
            if (r == null || r.isEmpty()) continue;
            float radius = Math.min(r.width(), r.height()) / 2f - w / 2f;              // por dentro del borde
            if (radius <= w) continue;
            int save = c.save();
            c.translate(r.centerX(), r.centerY());
            c.scale(radius, radius);
            paint.setStrokeWidth(w / radius);
            c.drawCircle(0f, 0f, 1f, paint);
            c.restoreToCount(save);
        }
    }
}
