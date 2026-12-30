package ikken.web.chart

import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

// The whole surface of ECharts that Ikken uses (ADR 0014). Options are plain JavaScript objects.

/** `echarts.mjs` registers the line, bar, pie, sankey and scatter charts, the grid, the tooltip and the canvas renderer. */
@JsModule("./echarts.mjs")
@JsNonModule
internal external object ECharts {
    fun init(dom: HTMLElement): EChartsInstance
}

/** Opaque: `dynamic` cannot be the type of a composable's parameter (Compose compiler crash, spike 0.2a). */
internal external interface EChartsOption

internal external interface EChartsInstance {
    /** [notMerge] replaces the previous option; series keep their view — and animate from their old shape — by `id`. */
    fun setOption(option: EChartsOption, notMerge: Boolean)
    fun resize()
    /** The value of the axis [finder] names at [pixel], from the chart's left edge. */
    fun convertFromPixel(finder: dynamic, pixel: Double): Double
    /** The pixel, from the chart's left edge, of [value] on the axis [finder] names. */
    fun convertToPixel(finder: dynamic, value: Double): Double
    fun on(event: String, handler: (dynamic) -> Unit)
    /** An action of ECharts, as a pointer would cause it (`hideTip`, `updateAxisPointer`). */
    fun dispatchAction(action: dynamic)
    fun dispose()
}

internal external class ResizeObserver(callback: () -> Unit) {
    fun observe(target: Element)
    fun disconnect()
}
