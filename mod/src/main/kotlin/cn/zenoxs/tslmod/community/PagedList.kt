package cn.zenoxs.tslmod.community

/**
 * 游标分页列表（信息流、评论）。每次 [begin] 开一代：刷新时旧一代的迟到结果作废；按 id 去重，
 * 置顶帖之类在后续页重复出现也只保留第一次。只在主线程上使用。
 */
class PagedList<T>(private val idOf: (T) -> String) {
    var items: List<T> = emptyList()
        private set
    var nextCursor: String? = null
        private set
    /** 已经加载过至少一页，且服务端说没有更多了。 */
    var exhausted = false
        private set
    var loading = false
        private set
    var loaded = false
        private set
    var error: UiText? = null
        private set
    var totalCount: Int? = null
        private set
    /** 每次内容变化加一，界面据此判断是否需要重新排版。 */
    var version = 0
        private set
    private var generation = 0

    val canLoadMore get() = loaded && !exhausted && !loading && error == null

    /** 刷新（[reset]）或加载下一页；返回本次的代号与要带的游标，不需要加载时返回 null。 */
    fun begin(reset: Boolean): Request? {
        if (reset) {
            generation++
            items = emptyList(); nextCursor = null; exhausted = false; loaded = false; totalCount = null
        } else if (loading || exhausted || (loaded && nextCursor == null)) {
            return null
        }
        loading = true
        error = null
        version++
        return Request(generation, if (reset) null else nextCursor)
    }

    fun onPage(request: Request, page: Page<T>) {
        if (request.generation != generation) return
        val seen = items.mapTo(HashSet(), idOf)
        items = items + page.items.filter { seen.add(idOf(it)) }
        nextCursor = page.nextCursor
        exhausted = page.nextCursor == null
        totalCount = page.totalCount ?: totalCount
        loading = false
        loaded = true
        version++
    }

    fun onError(request: Request, message: UiText) {
        if (request.generation != generation) return
        loading = false
        error = message
        version++
    }

    /** 清空回到未加载状态（退出登录等）；在途结果作废。 */
    fun clear() {
        generation++
        items = emptyList(); nextCursor = null; exhausted = false; loaded = false; loading = false; error = null; totalCount = null
        version++
    }

    /** 允许在出错后重试下一页（「加载更多」按钮）。 */
    fun clearError() {
        if (error != null) { error = null; version++ }
    }

    fun update(id: String, transform: (T) -> T) {
        var changed = false
        items = items.map { if (idOf(it) == id) transform(it).also { changed = true } else it }
        if (changed) version++
    }

    fun remove(id: String) {
        val next = items.filterNot { idOf(it) == id }
        if (next.size != items.size) { items = next; version++ }
    }

    fun append(item: T) {
        if (items.none { idOf(it) == idOf(item) }) { items = items + item; version++ }
    }

    data class Request(val generation: Int, val cursor: String?)
}
