package atlas.core

/**
 * Mermaid flowchart TB/TD 子集的纯逻辑：解析、分层与 SVG 导出。
 *
 * 解析与分层原位于 ui/MermaidChart.kt（Compose 绘制专用）；下沉 core 后
 * 题库导出（QuizExport）可复用同一子集语义生成 SVG，无需外部 graphviz。
 * 超出子集返回 null，调用方回退为代码块展示（与 UI 行为一致）。
 */

/** 节点 = id to 标签，边 = from to 标签。 */
data class MermaidGraph(val nodes: List<Pair<String, String>>, val edges: List<Triple<String, String, String?>>)

private val mermaidNodeDef = Regex("^([A-Za-z0-9_]+)\\[\"([^\"]*)\"\\]$")
private val mermaidEdgeMidLabel = Regex("^([A-Za-z0-9_]+)\\s*--\\s*\"([^\"]*)\"\\s*-->\\s*([A-Za-z0-9_]+)$")
private val mermaidEdgePipeLabel = Regex("^([A-Za-z0-9_]+)\\s*-->\\s*\\|\\s*\"([^\"]*)\"\\s*\\|\\s*([A-Za-z0-9_]+)$")
private val mermaidEdgePlain = Regex("^([A-Za-z0-9_]+)\\s*-->\\s*([A-Za-z0-9_]+)$")
private val mermaidBareNode = Regex("^([A-Za-z0-9_]+)$")
private val mermaidDeclaration = Regex("^(flowchart|graph)\\s+(TB|TD)\\s*$")

/** 解析 flowchart TB/TD 的节点定义、带标签边、普通边与裸节点引用；遇未知语法、缺节点或缺边返回 null。 */
internal fun parseMermaidFlowchart(lines: List<String>): MermaidGraph? {
    var declared = false
    val nodeLabels = linkedMapOf<String, String>()
    val edges = linkedSetOf<Triple<String, String, String?>>()
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("%%")) continue
        if (!declared) {
            if (mermaidDeclaration.matches(line)) declared = true else return null
            continue
        }
        mermaidNodeDef.matchEntire(line)?.let { nodeLabels[it.groupValues[1]] = it.groupValues[2]; continue }
        mermaidEdgeMidLabel.matchEntire(line)?.let {
            edges += Triple(it.groupValues[1], it.groupValues[3], it.groupValues[2]); continue
        }
        mermaidEdgePipeLabel.matchEntire(line)?.let {
            edges += Triple(it.groupValues[1], it.groupValues[3], it.groupValues[2]); continue
        }
        mermaidEdgePlain.matchEntire(line)?.let {
            edges += Triple(it.groupValues[1], it.groupValues[2], null); continue
        }
        mermaidBareNode.matchEntire(line)?.let { nodeLabels.putIfAbsent(it.groupValues[1], it.groupValues[1]); continue }
        return null
    }
    if (!declared || nodeLabels.isEmpty() || edges.isEmpty()) return null
    edges.forEach { (from, to, _) ->
        nodeLabels.putIfAbsent(from, from)
        nodeLabels.putIfAbsent(to, to)
    }
    return MermaidGraph(nodeLabels.toList(), edges.toList())
}

/** Kahn 最长路径分层：返回按层分组的节点 id（保持文档顺序）；存在环或悬空端点返回 null。 */
internal fun mermaidLayerRows(graph: MermaidGraph): List<List<String>>? {
    val ids = graph.nodes.map { it.first }
    val indegree = ids.associateWith { 0 }.toMutableMap()
    val outgoing = ids.associateWith { mutableListOf<String>() }.toMutableMap()
    graph.edges.forEach { (from, to, _) ->
        if (from !in indegree || to !in indegree) return null
        indegree[to] = indegree[to]!! + 1
        outgoing[from]!! += to
    }
    val layer = mutableMapOf<String, Int>()
    val queue = ArrayDeque<String>()
    ids.forEach { id -> if (indegree[id] == 0) { layer[id] = 0; queue += id } }
    var head = 0
    while (head < queue.size) {
        val id = queue[head++]
        val next = layer[id]!! + 1
        for (child in outgoing[id]!!) {
            if (next > (layer[child] ?: -1)) layer[child] = next
            indegree[child] = indegree[child]!! - 1
            if (indegree[child] == 0) queue += child
        }
    }
    if (layer.size != ids.size) return null
    return layer.entries
        .groupBy({ it.value }, { it.key })
        .toSortedMap()
        .values
        .map { row -> row.sortedBy { ids.indexOf(it) } }
}

/** SVG 导出配色：节点填充/描边/文字、边与边标签文字。面板底色由外层 .fig 容器提供。 */
data class MermaidSvgColors(
    val nodeFill: String,
    val nodeStroke: String,
    val nodeText: String,
    val edge: String,
    val edgeText: String,
)

private fun xmlEscape(s: String): String = s
    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;")

/** 估算文本显示宽度：CJK 全角按字号计，其余按 0.62 倍字号计（无字体测量，导出专用近似）。 */
private fun textWidth(s: String, fontSize: Double): Double {
    var w = 0.0
    for (ch in s) {
        w += if (ch.code > 0x2E7F) fontSize else fontSize * 0.62
    }
    return w
}

/**
 * 把分层结果渲染为内联 SVG：层内水平居中、圆角节点、折线箭头与边标签 chip。
 * 同一源/靶的多条边在首末竖线段上按序号横向错开，避免重叠。
 */
internal fun mermaidSvg(graph: MermaidGraph, rows: List<List<String>>, colors: MermaidSvgColors): String {
    val nodeFs = 13.0
    val edgeFs = 11.0
    val padX = 14.0
    val nodeH = 34.0
    val gapX = 30.0
    val gapY = 58.0
    val margin = 24.0
    val labels = graph.nodes.toMap()
    val widths = labels.mapValues { (_, label) -> textWidth(label, nodeFs) + padX * 2 }
    val rowWidths = rows.map { row -> row.sumOf { widths[it]!! } + gapX * (row.size - 1) }
    val canvasW = (rowWidths.maxOrNull() ?: 0.0) + margin * 2
    val canvasH = margin * 2 + rows.size * nodeH + (rows.size - 1) * gapY

    val topLeft = mutableMapOf<String, Pair<Double, Double>>()
    rows.forEachIndexed { ri, row ->
        var x = (canvasW - rowWidths[ri]) / 2
        val y = margin + ri * (nodeH + gapY)
        for (id in row) {
            topLeft[id] = x to y
            x += widths[id]!! + gapX
        }
    }

    val outDegree = graph.edges.groupingBy { it.first }.eachCount()
    val inDegree = graph.edges.groupingBy { it.second }.eachCount()
    val outSeen = mutableMapOf<String, Int>()
    val inSeen = mutableMapOf<String, Int>()

    val sb = StringBuilder()
    sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${canvasW.toInt()}\" height=\"${canvasH.toInt()}\" ")
    sb.append("viewBox=\"0 0 ${canvasW.toInt()} ${canvasH.toInt()}\" font-family=\"Noto Sans CJK SC, Noto Sans SC, sans-serif\">")
    // 边先画，节点压在上层
    for ((from, to, label) in graph.edges) {
        val (fx, fy) = topLeft[from] ?: continue
        val (tx, ty) = topLeft[to] ?: continue
        val fw = widths[from]!!
        val tw = widths[to]!!
        val oi = outSeen.getOrDefault(from, 0).also { outSeen[from] = it + 1 }
        val ii = inSeen.getOrDefault(to, 0).also { inSeen[to] = it + 1 }
        val sx = fx + fw / 2 + (oi - (outDegree[from]!! - 1) / 2.0) * 14
        val ex = tx + tw / 2 + (ii - (inDegree[to]!! - 1) / 2.0) * 14
        val sy = fy + nodeH
        val ey = ty
        val midY = (sy + ey) / 2
        sb.append("<path d=\"M $sx $sy L $sx $midY L $ex $midY L $ex ${ey - 6}\" fill=\"none\" stroke=\"${colors.edge}\" stroke-width=\"1.4\"/>")
        sb.append("<path d=\"M ${ex - 4} ${ey - 7} L $ex ${ey - 1} L ${ex + 4} ${ey - 7} Z\" fill=\"${colors.edge}\"/>")
        if (label != null) {
            val lw = textWidth(label, edgeFs) + 12
            val lx = (sx + ex) / 2 - lw / 2
            val ly = midY - 9
            sb.append("<rect x=\"$lx\" y=\"$ly\" width=\"$lw\" height=\"18\" rx=\"4\" fill=\"${colors.nodeFill}\" stroke=\"${colors.nodeStroke}\" stroke-width=\"0.8\"/>")
            sb.append("<text x=\"${(sx + ex) / 2}\" y=\"${midY + 4}\" font-size=\"$edgeFs\" fill=\"${colors.edgeText}\" text-anchor=\"middle\">${xmlEscape(label)}</text>")
        }
    }
    for ((id, label) in graph.nodes) {
        val (x, y) = topLeft[id] ?: continue
        val w = widths[id]!!
        sb.append("<rect x=\"$x\" y=\"$y\" width=\"$w\" height=\"$nodeH\" rx=\"8\" fill=\"${colors.nodeFill}\" stroke=\"${colors.nodeStroke}\" stroke-width=\"1.2\"/>")
        sb.append("<text x=\"${x + w / 2}\" y=\"${y + nodeH / 2 + 4.5}\" font-size=\"$nodeFs\" fill=\"${colors.nodeText}\" text-anchor=\"middle\">${xmlEscape(label)}</text>")
    }
    sb.append("</svg>")
    return sb.toString()
}