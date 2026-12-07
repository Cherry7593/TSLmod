package cn.zenoxs.tslmod.client

/**
 * TSLmod 客户端功能模块统一入口。
 *
 * 每个独立功能放在 `cn.zenoxs.tslmod.client.<模块>` 子包下，提供一个实现此接口的
 * `<模块>Module` 单例，并在 [TslModClient] 中登记即可，避免启动入口散落各处调用。
 */
interface TslClientModule {
    val id: String
    fun install(version: String)
}
