package top.mlyr.subscreen

import top.mlyr.subscreencenter.BuildConfig

/**
 * Build metadata accessor. Mirrors REAREye's gropify-generated AppProperties.
 */
object AppProperties {
    val PROJECT_APP_VERSION_NAME: String = BuildConfig.VERSION_NAME
    val PROJECT_APP_VERSION_CODENAME: String = BuildConfig.VERSION_CODENAME
    val GIT_HASH: String = BuildConfig.GIT_HASH
    val GIT_BRANCH: String = BuildConfig.GIT_BRANCH
    val BUILD_NUMBER: Int = BuildConfig.BUILD_NUMBER
    val BUILD_CHANNEL: String = BuildConfig.BUILD_CHANNEL

    val fullVersion: String
        get() = "$PROJECT_APP_VERSION_NAME-$GIT_HASH-r$BUILD_NUMBER-$BUILD_CHANNEL"
}
