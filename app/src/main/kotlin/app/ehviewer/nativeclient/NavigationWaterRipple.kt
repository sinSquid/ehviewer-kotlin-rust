package app.ehviewer.nativeclient

import android.annotation.TargetApi
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

internal class NavigationGlassBackdrop(val layer: GraphicsLayer) {
    var coordinates: LayoutCoordinates? = null
    var sampleTop: Int = 0
}

@Composable
internal fun rememberNavigationGlassBackdrop(): NavigationGlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { NavigationGlassBackdrop(layer) }
}

@Composable
internal fun NavigationWaterRipple(
    modifier: Modifier,
    position: Offset,
    progress: () -> Float,
    opacity: () -> Float,
    backdrop: NavigationGlassBackdrop,
    glass: Brush,
    glassCoordinates: LayoutCoordinates?,
    palette: NavigationColors,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val sampledGlass = rememberGraphicsLayer()
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) WaterSurfaceShader() else null
    }
    val horizontalInset = 4.dp
    val verticalInset = 3.dp
    Box(
        modifier.padding(horizontal = horizontalInset, vertical = verticalInset)
            .clip(RoundedCornerShape(14.dp))
            .onGloballyPositioned { coordinates = it }
            .drawWithCache {
                val origin = if (position.isSpecified) {
                    Offset(position.x - horizontalInset.roundToPx(), position.y - verticalInset.roundToPx())
                } else {
                    Offset(size.width / 2f, size.height / 2f)
                }
                val radius = minOf(
                    (size.width + 2 * horizontalInset.toPx()) * 0.325f,
                    (size.height + 2 * verticalInset.toPx()) * 0.45f,
                )
                val layerSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                val contour = Path()
                onDrawBehind {
                    val time = progress()
                    val visibility = opacity()
                    if (radius <= 0f || time >= 1f || visibility <= 0f) return@onDrawBehind
                    val rippleCoordinates = coordinates
                    val backdropCoordinates = backdrop.coordinates
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null &&
                        rippleCoordinates?.isAttached == true && backdropCoordinates?.isAttached == true &&
                        glassCoordinates?.isAttached == true && backdrop.layer.size != IntSize.Zero
                    ) {
                        val backdropOffset = rippleCoordinates.localPositionOf(
                            backdropCoordinates, Offset(0f, backdrop.sampleTop.toFloat()),
                        )
                        val glassOffset = rippleCoordinates.localPositionOf(glassCoordinates, Offset.Zero)
                        sampledGlass.record(size = layerSize) {
                            translate(backdropOffset.x, backdropOffset.y) { drawLayer(backdrop.layer) }
                            translate(glassOffset.x, glassOffset.y) {
                                drawRect(glass, size = Size(glassCoordinates.size.width.toFloat(), glassCoordinates.size.height.toFloat()))
                            }
                        }
                        sampledGlass.renderEffect = shader.effect(origin, size, radius, time, visibility, palette)
                        drawLayer(sampledGlass)
                    } else {
                        drawRippleLighting(contour, origin, radius, time, visibility, palette)
                    }
                }
            },
    )
}

@TargetApi(33)
private class WaterSurfaceShader {
    private val shader = RuntimeShader(waterSurfaceShaderSource)

    fun effect(
        origin: Offset, size: Size, radius: Float, time: Float, visibility: Float, palette: NavigationColors,
    ): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("origin", origin.x, origin.y)
        shader.setFloatUniform("bounds", size.width, size.height)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("visibility", visibility)
        shader.setFloatUniform("sheenStrength", palette.sheen)
        shader.setFloatUniform("shadowTint", palette.shaderShadow.red, palette.shaderShadow.green, palette.shaderShadow.blue)
        shader.setFloatUniform("lightTint", palette.shaderLight.red, palette.shaderLight.green, palette.shaderLight.blue)
        return RenderEffect.createRuntimeShaderEffect(shader, "glass").asComposeRenderEffect()
    }
}

private fun DrawScope.drawRippleLighting(
    contour: Path, origin: Offset, radius: Float, time: Float, visibility: Float, palette: NavigationColors,
) {
    val highlight = palette.highlight
    val shadow = palette.shadow
    val lifetime = visibility * (1f - time) * (1f - time)
    val impact = (1f - time * 4.2f).coerceAtLeast(0f) * visibility
    if (impact > 0f) {
        val rim = radius * (0.23f + time)
        drawCircle(
            Brush.radialGradient(
                0f to shadow.copy(alpha = 0.48f * impact),
                0.65f to shadow.copy(alpha = 0.22f * impact),
                0.83f to highlight.copy(alpha = 0.7f * impact),
                1f to Color.Transparent,
                center = origin, radius = rim,
            ),
            radius = rim, center = origin,
        )
    }
    for (wave in 0..2) {
        val age = time - wave * 0.10f
        if (age <= 0f) continue
        val travel = radius * (0.14f + age * (1.32f - 0.70f * age))
        val alpha = lifetime * (0.7f - wave * 0.16f) * (age * 28f).coerceAtMost(1f) * exp(-age)
        contour.rewind()
        val phase = time * 2.8f + wave * 0.6f
        for (segment in 0 until 48) {
            val angle = (segment * 2 * PI / 48).toFloat()
            val drift = 0.16f * sin(2f * angle + phase) +
                0.10f * cos(3f * angle - phase) + 0.04f * sin(5f * angle + phase)
            val distance = travel * (1f + drift)
            val x = origin.x + distance * cos(angle)
            val y = origin.y + distance * sin(angle)
            if (segment == 0) contour.moveTo(x, y) else contour.lineTo(x, y)
        }
        contour.close()
        drawPath(contour, shadow, alpha = alpha * 0.35f, style = Stroke(2.5.dp.toPx()))
        drawPath(contour, highlight, alpha = alpha * 0.65f, style = Stroke(1.dp.toPx()))
    }
}

// A central cavity rebounds while a damped packet moves outward. The slope of the
// resulting height field bends the already blurred glass and determines its lighting.
private const val waterSurfaceShaderSource = """
uniform shader glass;
uniform float2 origin;
uniform float2 bounds;
uniform float radius;
uniform float time;
uniform float visibility;
uniform float sheenStrength;
uniform float3 shadowTint;
uniform float3 lightTint;

float bell(float distance, float spread) {
    float x = distance / spread;
    return exp(-x * x);
}

float surfaceHeight(float2 point) {
    float r = length(point);
    float angle = r > 0.02 ? atan(point.y, point.x) : 0.0;
    float angularWeight = smoothstep(0.035, 0.15, r);
    float strike = -0.95 * smoothstep(0.0, 0.032, time) * exp(-time * 15.0);
    float rebound = 0.38 * bell(time - 0.18, 0.075);
    float pit = (strike + rebound) * bell(r, 0.115 + time * 0.10);
    float rimWobble = 0.12 * sin(3.0 * angle - time * 3.4) + 0.065 * cos(5.0 * angle + time * 2.2);
    float rimRadius = (0.12 + time * 1.05) * (1.0 + angularWeight * rimWobble);
    float rim = 0.38 * bell(r - rimRadius, 0.05 + time * 0.08)
        * smoothstep(0.0, 0.04, time) * exp(-time * 9.0);
    // Propagation speed varies by direction. The radial phase also bends successive
    // crests differently instead of stamping the same outline for every crest.
    float drift = 0.16 * sin(2.0 * angle + time * 1.8)
        + 0.10 * cos(3.0 * angle - time * 2.6)
        + 0.04 * sin(5.0 * angle + r * 4.1 + time);
    float bend = 0.028 * sin(4.0 * angle + r * 13.0 - time * 3.3);
    float distance = r - (0.06 + time * (1.40 - time * 0.43)) * (1.0 + angularWeight * drift)
        - angularWeight * bend;
    float packet = sin(distance * (53.0 - 10.0 * time))
        * bell(distance, 0.095 + time * 0.085)
        * smoothstep(0.035, 0.15, time)
        * 0.20 * (0.91 + 0.16 * angularWeight * sin(3.0 * angle + r * 8.0 + time)) * exp(-time * 2.6);
    return pit + rim + packet;
}

half4 main(float2 pixel) {
    float2 point = (pixel - origin) / radius;
    float edge = 1.0 - smoothstep(0.82, 1.0, length(point));
    float fade = (1.0 - smoothstep(0.65, 1.0, time)) * visibility * edge;
    if (fade <= 0.0) return half4(0.0);
    float sampleStep = 0.014;
    float2 slope = float2(
        surfaceHeight(point + float2(sampleStep, 0.0)) - surfaceHeight(point - float2(sampleStep, 0.0)),
        surfaceHeight(point + float2(0.0, sampleStep)) - surfaceHeight(point - float2(0.0, sampleStep))
    ) / (2.0 * sampleStep);
    float2 displaced = pixel - clamp(slope, float2(-2.5), float2(2.5)) * radius * 0.055 * fade;
    half4 sample = glass.eval(clamp(displaced, float2(0.5), bounds - float2(0.5)));
    float light = dot(slope, float2(-0.42, -0.91));
    float cavity = max(0.0, -surfaceHeight(point));
    float shadow = clamp(-light * 0.17 + cavity * 0.32, 0.0, 0.68);
    float sheen = smoothstep(0.12, 1.65, light) * sheenStrength;
    half3 shaded = mix(sample.rgb, half3(shadowTint), half(shadow));
    shaded = mix(shaded, half3(lightTint), half(sheen));
    float coverage = fade * smoothstep(0.006, 0.24, max(length(slope), cavity));
    return half4(shaded * half(coverage), half(coverage));
}
"""
