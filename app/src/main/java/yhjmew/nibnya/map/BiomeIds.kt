package yhjmew.nibnya.map

/**
 * Bedrock 群系 id → Java 群系 id（2026-12-12）。
 *
 * ## 为什么需要这张表
 *
 * 存档里写的是 **Bedrock** 的群系 id，而 [BiomeColors] 那张配色表和
 * 选择器用的都是 **Java（Chunkbase）** 的 id —— 两套编号体系不同。
 *
 * 例：樱花树林在 Bedrock 是 192，在 Java 是 185。
 * 不做转换的话，「选中樱花树林」拿到的是 185，去比对存档里的 192，
 * 永远不相等 —— 玩家自己走过的樱花林会被当成别的群系盖进遮罩，
 * 而没去过的区域（种子推演，输出 Java id）却显示正常。
 * 这正是用户反馈的「探索过的樱花丛林依旧被遮罩」。
 *
 * ## 表怎么来的
 *
 * 按**英文名**对齐，而不是按数字：
 *   · Bedrock 侧取自 bedrock-level 的 `data/biome_color.json`
 *   · Java 侧取自 Chunkbase 的 `rt({id, key, ...})` 表
 *
 * 命名差异靠别名处理（如 Bedrock 的 `swampland` = Java 的 `swamp`、
 * `roofed_forest` = `dark_forest`、`mesa` = `badlands`）。
 * 同一个 Bedrock id 可能对应同一个 Java id 的多个变体（如各类 mesa
 * 都归到 badlands），这是有意为之：选择器只有 Java 的粒度。
 */
object BiomeIds {

    /**
     * 转换到 Java id；表里没有的原样返回。
     *
     * 表里没有说明是新版本加入的群系 —— 原样返回至少不会误判成
     * 别的群系，最坏情况是它在选择器里选不到。
     */
    fun toJava(bedrockId: Int): Int = MAP[bedrockId] ?: bedrockId

    private val MAP: Map<Int, Int> = mapOf(
        0 to 0,
        1 to 1,
        2 to 2,
        3 to 3,
        4 to 4,
        5 to 5,
        6 to 6,
        7 to 7,
        8 to 8,
        9 to 9,
        10 to 10,
        11 to 11,
        12 to 12,
        13 to 12,
        14 to 14,
        15 to 14,
        16 to 16,
        17 to 2,
        18 to 4,
        19 to 5,
        20 to 3,
        21 to 21,
        22 to 21,
        23 to 23,
        24 to 24,
        25 to 25,
        26 to 26,
        27 to 27,
        28 to 27,
        29 to 29,
        30 to 30,
        31 to 30,
        32 to 32,
        33 to 32,
        34 to 18,
        35 to 35,
        36 to 36,
        37 to 37,
        38 to 37,
        39 to 37,
        40 to 44,
        41 to 44,
        42 to 45,
        43 to 48,
        44 to 46,
        45 to 49,
        46 to 10,
        47 to 50,
        48 to 168,
        49 to 168,
        129 to 1,
        130 to 2,
        131 to 131,
        132 to 132,
        133 to 5,
        134 to 6,
        140 to 140,
        149 to 21,
        151 to 23,
        155 to 155,
        156 to 155,
        157 to 29,
        158 to 30,
        160 to 160,
        161 to 160,
        162 to 18,
        163 to 163,
        164 to 36,
        165 to 165,
        166 to 37,
        167 to 37,
        178 to 170,
        179 to 171,
        180 to 172,
        181 to 173,
        182 to 181,
        183 to 180,
        184 to 179,
        185 to 178,
        186 to 177,
        187 to 175,
        188 to 174,
        189 to 182,
        190 to 183,
        191 to 184,
        192 to 185,
        193 to 186,
    )
}
