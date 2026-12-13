package cn.zenoxs.tslmod.beacon

object BeaconTerrainSampling {
    private const val FRESH_TICKS = 1200
    private val nearestFirst = buildList {
        val r = BeaconUiCodec.GRID_RADIUS
        for (z in -r..r) for (x in -r..r) add(ChunkOffset(x, z))
    }.sortedBy { it.dx * it.dx + it.dz * it.dz }

    /** 仅缺失的中心格允许同步采样。其他已加载的旧格插到后台队列前，不丢失原有刷新任务。 */
    fun prioritize(
        queue: LinkedHashSet<Long>, cache: BeaconTerrainCache, sampledAt: Map<Long, Long>, ticks: Long,
        cx: Int, cz: Int, radius: Int, loaded: (Int, Int) -> Boolean,
    ): Boolean {
        var sampleCenter = false
        for (offset in nearestFirst.asReversed()) {
            if (!offset.within(radius)) continue
            val x = cx + offset.dx
            val z = cz + offset.dz
            val key = BeaconTerrainCache.key(x, z)
            val cached = cache.contains(x, z)
            val last = sampledAt[key]
            if (cached && last != null && ticks - last < FRESH_TICKS) continue
            if (!loaded(x, z)) continue
            if (!cached && x == cx && z == cz) {
                queue.remove(key)
                sampleCenter = true
            } else {
                queue.addFirst(key)
            }
        }
        return sampleCenter
    }
}
