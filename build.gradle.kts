// 只挂 AGP，不挂 Kotlin 插件 —— 全工程纯 Java，构建链路越短越不容易坏。
plugins {
    id("com.android.application") version "9.0.1" apply false
}
