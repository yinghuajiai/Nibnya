package yhjmew.nibnya.map

import android.graphics.Bitmap
import yhjmew.nibnya.db.LevelDb
import kotlin.math.floor

/**
 * 群系高亮遮罩（2026-12-12 重做）。
 *
 * ## 为什么不再做成 TileSource
 *
 * 之前把群系层实现成瓦片数据源，和主地图共用同一套管线 ——
 * 请求队列、缓存键、版本号、异步渲染回调。那条链路上先后出过
 * key 错位、版本号竞态、pending 死锁、渲染太慢被打断等问题，
 * 每一处都会让整层彻底不显示。
 *
 * 遮罩不需要这些。它是视口和筛选的**纯函数**：
 * ```
 * 遮罩 = f(视口范围, 选中的群系集合)
 * ```
 * 没有"哪一块过期"，也就不存在状态机 bug。
 *
 * ## 渲染规则
 * ```
 * 灰色   → 这里不是选中的群系
 * 透明   → 这里是选中的群系
 * 透明   → 群系未知（没数据就不盖，不误导）
 * ```
 *
 * 数据来源优先存档实测，缺失时用种子推演 —— 两者都在
 * [biomeAt] 里统一处理。
 */
class BiomeMask(
    private val db: LevelDb,
) {

    companion object {
        /**
         * 每个采样点覆盖多少屏幕像素。
         *
         * 2 表示遮罩分辨率是屏幕的一半。群系边界本来就是一格 4 方块
         * 以上的量级，再细没有意义，只会让耗时翻倍。
         */
        const val SAMPLE_STEP = 2

        /** 遮罩颜色：半透明黑 + 轻微去饱和。 */
        private const val MASK_COLOR = 0x8C000000.toInt()

        /** 区块群系缓存上限。每条约 1 KB。 */
        private const val MAX_CHUNKS = 4096

        /** 「这个区块没有群系数据」的哨兵，避免反复读库。 */
        private val EMPTY = IntArray(256) { -1 }
    }

    private val reader = ChunkReader(db)

    /** 种子推演源；null = 只用存档数据。 */
    @Volatile
    var seedSource: SeedTerrainSource? = null

    @Volatile
    var dim: Int = 0

    /** 当前选中的群系；null / 空 = 不高亮（返回 null，不画遮罩）。 */
    @Volatile
    private var highlight: Set<Int>? = null

    /** 区块群系缓存：区块坐标 → 256 列 id（-1 表示无数据）。 */
    private val chunks = object : LinkedHashMap<Long, IntArray?>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray?>?) =
            size > MAX_CHUNKS
    }

    /** 遮罩浓度，0..255。用户可调。 */
    @Volatile
    var alpha: Int = 0x8C

    fun setHighlight(ids: Set<Int>?) {
        highlight = if (ids.isNullOrEmpty()) null else ids
    }

    fun highlightIds(): Set<Int>? = highlight

    /** 清空区块缓存（切维度 / 换世界）。 */
    @Synchronized
    fun clear() {
        synchronized(chunks) { chunks.clear() }
    }

    /**
     * 生成一张覆盖整个视口的遮罩位图。
     *
     * 必须在后台线程调用 —— 会读库、会调 JNI。
     *
     * @param centerX/centerZ 视口中心方块坐标
     * @param bpp 一个方块占多少像素
     * @param w/h 视口的像素尺寸
     * @return 遮罩位图；没有高亮或算不出任何群系时返回 null
     */
    fun build(
        centerX: Double,
        centerZ: Double,
        bpp: Float,
        w: Int,
        h: Int,
    ): Bitmap? {
        val hl = highlight ?: return null
        if (w <= 0 || h <= 0 || bpp <= 0f) return null

        val step = SAMPLE_STEP
        val cols = (w + step - 1) / step
        val rows = (h + step - 1) / step
        if (cols <= 0 || rows <= 0) return null

        /*
         * 先把整片视口的推演结果一次算出来。
         *
         * 批量接口（nativeBiomeGrid）建一次生成器就够，耗时是毫秒级；
         * 逐点调用会重建 16384 次噪声器，那是两秒级。
         * 但 cubiomes 的 scale 只接受 1/4/16/64/256，所以按 bpp
         * 选一个最接近的档位。
         */
        val blockW = (w * bpp).toInt() + 1
        val blockH = (h * bpp).toInt() + 1
        val left = (centerX - w / 2.0 * bpp).toInt()
        val top = (centerZ - h / 2.0 * bpp).toInt()

        /*
         * 推演网格是**正方形**（原生接口只接受一个 cells 参数）。
         *
         * ⚠️ 步长必须用 cellN 本身，不能分别用 screenCols/screenRows：
         * 原生返回的是 cells×cells 的行优先数组，索引按
         * `gz * cells + gx` 才对齐；用别的步长会整体错位，
         * 遮罩形状和实际群系对不上。
         */
        val gridScale = pickScale(bpp * step)
        var seedGrid: IntArray? = null
        var gridN = 0
        seedSource?.let { src ->
            gridN = maxOf(
                (blockW + gridScale - 1) / gridScale,
                (blockH + gridScale - 1) / gridScale,
            )
            // 上限保护：某些极端缩放下格子数会爆炸
            if (gridN in 1..512) {
                seedGrid = src.biomeGrid(left, top, gridN, gridScale)
            }
        }

        val pixels = IntArray(cols * rows)
        var painted = false

        for (ry in 0 until rows) {
            val py = ry * step
            for (rx in 0 until cols) {
                val px = rx * step

                // 屏幕像素 → 方块坐标
                val bx = centerX + (px - w / 2.0) * bpp
                val bz = centerZ + (py - h / 2.0) * bpp

                val (savedId, seedId) = idsAt(
                    bx.toInt(), bz.toInt(),
                    seedGrid, left, top, gridScale, gridN,
                )
                if (savedId < 0 && seedId < 0) continue   // 两边都未知：不盖
                /*
                 * 两个来源取**并集**（2026-12-12）。
                 *
                 * 存档用的是 Bedrock 原始群系 id，推演用的是 cubiomes 的
                 * id —— 两套编码并不完全一致。只要有一边认为「这是选中的
                 * 群系」就露出，否则会出现「推演区亮了、玩家自己走过的
                 * 同一片樱花林却被盖住」这种自相矛盾的结果。
                 */
                if (savedId in hl || seedId in hl) continue

                /*
                 * alpha 只写低 24 位之外的高位会得到「黑色」，
                 * 这里直接用 alpha << 24（ARGB 里的黑色）。
                 */
                pixels[ry * cols + rx] = (alpha and 0xFF) shl 24
                painted = true
            }
        }

        if (!painted) return null

        val bmp = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, cols, 0, 0, cols, rows)

        /*
         * 记下这张位图对应的「左上角方块坐标」和「每像素多少方块」。
         *
         * 绘制端必须用这两个值把位图贴回世界坐标 —— 直接拉伸铺满
         * 屏幕的话，地图一移动遮罩就停在原地，灰色会盖到错误的位置
         * （用户 2026-12-12 反馈「遮罩是静止的，不会跟着地图走」）。
         */
        originX = left
        originZ = top
        blocksPerPixel = bpp * step

        return bmp
    }

    /** 最近一次生成的遮罩对应的左上角方块坐标与缩放。 */
    @Volatile
    var originX: Int = 0
        private set

    @Volatile
    var originZ: Int = 0
        private set

    /** 一个遮罩像素代表多少方块。 */
    @Volatile
    var blocksPerPixel: Float = 0f
        private set

    /** cubiomes 只接受这几个采样档位，取最接近的。 */
    private fun pickScale(target: Float): Int = when {
        target <= 1f -> 1
        target <= 4f -> 4
        target <= 16f -> 16
        target <= 64f -> 64
        else -> 256
    }

    /**
     * 同时取「存档」和「推演」两个群系 id；-1 表示该来源没有数据。
     *
     * ⚠️ 这里**绝不能**回退到 [SeedTerrainSource.biomeAt]。
     * 那是单点 JNI，每次都会重建整套噪声生成器；一个视口有十几万
     * 采样点，逐点调用会直接把遮罩拖到几十秒。
     *
     * 推演值只从已经算好的 `seedGrid` 里取。
     */
    private fun idsAt(
        bx: Int,
        bz: Int,
        seedGrid: IntArray?,
        left: Int,
        top: Int,
        gridScale: Int,
        gridN: Int,
    ): Pair<Int, Int> {
        val saved = savedAt(bx, bz) ?: -1

        var seed = -1
        if (seedGrid != null && gridN > 0) {
            val gx = (bx - left) / gridScale
            val gz = (bz - top) / gridScale
            if (gx in 0 until gridN && gz in 0 until gridN) {
                val idx = gz * gridN + gx
                if (idx in seedGrid.indices) {
                    val v = seedGrid[idx]
                    if (v >= 0) seed = v
                }
            }
        }

        return saved to seed
    }

    /** 存档里这个位置的群系；没有时返回 null。 */
    private fun savedAt(bx: Int, bz: Int): Int? {
        val cx = bx shr 4
        val cz = bz shr 4
        val packed = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

        /*
         * 缓存里用 EMPTY 哨兵表示「这个区块确实没有数据」。
         *
         * 直接存 null 的话，下次 get 拿到的还是 null，会被当成
         * 未缓存而重新读库 —— 未探索区域每帧都白读一遍。
         */
        val cols = synchronized(chunks) {
            if (chunks.containsKey(packed)) chunks[packed] else null
        } ?: run {
            val arr = readChunkBiomes(cx, cz)
            synchronized(chunks) { chunks[packed] = arr ?: EMPTY }
            arr
        } ?: return null

        val v = cols[((bx and 15) * 16) + (bz and 15)]
        return if (v >= 0) v else null
    }

    /**
     * 读一个区块的群系。
     *
     * ⚠️ 存档里是 **Bedrock** 的 id，必须经 [BiomeIds] 转成 Java id
     * （2026-12-12）。选择器和配色表都基于 Java 编号 ——
     * 不转换的话，樱花树林在存档里是 192、在选择器里是 185，
     * 永远匹配不上，玩家自己走过的区域就会全被盖进遮罩。
     */
    private fun readChunkBiomes(cx: Int, cz: Int): IntArray? {
        return try {
            val biomes = reader.readChunk(cx, cz, dim)?.biomes ?: return null
            val arr = IntArray(256) { k ->
                val raw = biomes.ids[k]
                if (raw >= 0) BiomeIds.toJava(raw) else -1
            }
            if (arr.any { it >= 0 }) arr else null
        } catch (_: Throwable) {
            null
        }
    }
}
